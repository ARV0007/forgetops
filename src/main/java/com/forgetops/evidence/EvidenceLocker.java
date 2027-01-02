package com.forgetops.evidence;

import com.forgetops.cartographer.LeadSource;
import com.forgetops.crypto.EnvelopeCipher;
import com.forgetops.evidence.EvidenceRepository.EvidenceRow;
import com.forgetops.keyvault.DataKey;
import com.forgetops.keyvault.KeyShreddedException;
import com.forgetops.keyvault.KeyVault;
import com.forgetops.lineage.LineageService;
import com.forgetops.subject.Subject;
import com.forgetops.subject.SubjectService;
import com.forgetops.surgeon.EvidenceStore;
import com.forgetops.surgeon.NeedleFinder.Needle;
import com.forgetops.surgeon.NeedleFinder.Weight;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

/**
 * ForgetOps' own notes about the person, kept the way ForgetOps asks everyone else to keep data:
 *   - encrypted under HER key (envelope encryption, exactly like her personal records), and
 *   - with a passport each, in the store "forgetops.evidence" (erasure method CRYPTO_SHRED).
 * SHRED_KEY runs last, so every step before it can read the phrases; after it, nobody can,
 * and her passports here turn NEUTRALIZED along with her records. We hold ourselves to our own rules.
 */
@Service
public class EvidenceLocker implements EvidenceStore, LeadSource {

    public static final String STORE = "forgetops.evidence";
    private static final String PURPOSE = "erasure-evidence";
    /** Day 12: rows of the Adversary's kit are marked "adversary-kit:<kind>:<weight>" in found_in. */
    static final String KIT = "adversary-kit:";
    /** Day 12: the Adversary's leads, "adversary-lead:<store>", the value being the copy's locator. */
    static final String LEAD = "adversary-lead:";

    /** What the operator may see about the locker: counts only, never the phrases. */
    public record LockerStatus(UUID subjectId, int kept, int readable) {
    }

    private final EvidenceRepository repository;
    private final SubjectService subjects;
    private final KeyVault keyVault;
    private final LineageService lineage;

    public EvidenceLocker(EvidenceRepository repository, SubjectService subjects, KeyVault keyVault,
                          LineageService lineage) {
        this.repository = repository;
        this.subjects = subjects;
        this.keyVault = keyVault;
        this.lineage = lineage;
    }

    @Override
    public List<String> phrases(UUID subjectId) {
        Subject subject = subjects.get(subjectId);
        List<String> out = new ArrayList<>();
        for (EvidenceRow row : repository.findBySubject(subjectId)) {
            if (isAdversary(row)) {
                continue;               // the Adversary's kit and leads are not Tracer phrases
            }
            String phrase = decrypt(subject, row);
            if (phrase != null) {
                out.add(phrase);
            }
        }
        return out;
    }

    /** Idempotent: Temporal may run the Tracer step twice, and the same phrase is only kept once. */
    @Override
    @Transactional
    public int keep(UUID subjectId, Collection<String> phrases, String foundIn) {
        Subject subject = subjects.get(subjectId);
        if (subject.hasBeenShredded()) {
            return 0;   // nothing can be encrypted under a destroyed key, and nothing needs to be
        }
        Set<String> known = new LinkedHashSet<>();
        phrases(subjectId).forEach(p -> known.add(p.toLowerCase(Locale.ROOT)));
        int added = 0;
        for (String phrase : phrases) {
            if (phrase == null || phrase.isBlank() || !known.add(phrase.trim().toLowerCase(Locale.ROOT))) {
                continue;
            }
            UUID id = UUID.randomUUID();
            DataKey dataKey = keyVault.generateDataKey(subject.keyName());
            try {
                byte[] ciphertext = EnvelopeCipher.encrypt(dataKey.plaintext(),
                        phrase.trim().getBytes(StandardCharsets.UTF_8), aad(id, subjectId));
                repository.insert(new EvidenceRow(id, subjectId, foundIn, dataKey.wrapped(), ciphertext));
                lineage.recordOriginal(subjectId, STORE, "evidence:" + id, PURPOSE);
            } finally {
                dataKey.wipe();
            }
            added++;
        }
        return added;
    }

    /**
     * Day 12: the Adversary's kit, taken before anything is erased: every needle with its kind and weight,
     * encrypted under her key like the phrases, one passport each. Once per person: a second call (Temporal
     * running the step again, or a later erasure) keeps the first kit. Returns how many needles were kept.
     */
    @Transactional
    public int keepKit(UUID subjectId, List<Needle> needles) {
        Subject subject = subjects.get(subjectId);
        if (subject.hasBeenShredded()) {
            return 0;
        }
        List<String> known = kit(subjectId).stream().map(Needle::value).toList();
        int added = 0;
        for (Needle needle : needles) {
            if (known.contains(needle.value())) {
                continue;
            }
            UUID id = UUID.randomUUID();
            DataKey dataKey = keyVault.generateDataKey(subject.keyName());
            try {
                byte[] ciphertext = EnvelopeCipher.encrypt(dataKey.plaintext(),
                        needle.value().getBytes(StandardCharsets.UTF_8), aad(id, subjectId));
                repository.insert(new EvidenceRow(id, subjectId, KIT + needle.kind() + ":" + needle.weight(),
                        dataKey.wrapped(), ciphertext));
                lineage.recordOriginal(subjectId, STORE, "evidence:" + id, PURPOSE);
            } finally {
                dataKey.wipe();
            }
            added++;
        }
        return added;
    }

    /** Day 12: the kit, decrypted. Empty if none was taken, and empty once her key is destroyed. */
    public List<Needle> kit(UUID subjectId) {
        Subject subject = subjects.get(subjectId);
        List<Needle> out = new ArrayList<>();
        for (EvidenceRow row : repository.findBySubject(subjectId)) {
            if (!isKit(row)) {
                continue;
            }
            String value = decrypt(subject, row);
            String tag = row.foundIn().substring(KIT.length());       // "record:phone:UNIQUE"
            int cut = tag.lastIndexOf(':');
            if (value != null && cut > 0) {
                out.add(new Needle(tag.substring(0, cut), value, Weight.valueOf(tag.substring(cut + 1))));
            }
        }
        return out;
    }

    /**
     * Day 12: copies the Adversary saw her in after the erasure. Encrypted under her key like everything
     * here (a locator can itself be personal data). Each one once. Returns how many were new.
     */
    @Transactional
    public int keepLeads(UUID subjectId, Collection<Lead> leads) {
        Subject subject = subjects.get(subjectId);
        if (subject.hasBeenShredded()) {
            return 0;
        }
        Set<Lead> known = new LinkedHashSet<>(leads(subjectId));
        int added = 0;
        for (Lead lead : leads) {
            if (!known.add(lead)) {
                continue;
            }
            UUID id = UUID.randomUUID();
            DataKey dataKey = keyVault.generateDataKey(subject.keyName());
            try {
                byte[] ciphertext = EnvelopeCipher.encrypt(dataKey.plaintext(),
                        lead.locator().getBytes(StandardCharsets.UTF_8), aad(id, subjectId));
                repository.insert(new EvidenceRow(id, subjectId, LEAD + lead.store(), dataKey.wrapped(), ciphertext));
                lineage.recordOriginal(subjectId, STORE, "evidence:" + id, PURPOSE);
            } finally {
                dataKey.wipe();
            }
            added++;
        }
        return added;
    }

    @Override
    public List<Lead> leads(UUID subjectId) {
        Subject subject = subjects.get(subjectId);
        List<Lead> out = new ArrayList<>();
        for (EvidenceRow row : repository.findBySubject(subjectId)) {
            if (row.foundIn() == null || !row.foundIn().startsWith(LEAD)) {
                continue;
            }
            String locator = decrypt(subject, row);
            if (locator != null) {
                out.add(new Lead(row.foundIn().substring(LEAD.length()), locator));
            }
        }
        return out;
    }

    private static boolean isKit(EvidenceRow row) {
        return row.foundIn() != null && row.foundIn().startsWith(KIT);
    }

    private static boolean isAdversary(EvidenceRow row) {
        return row.foundIn() != null && row.foundIn().startsWith("adversary-");
    }

    public LockerStatus status(UUID subjectId) {
        Subject subject = subjects.get(subjectId);
        List<EvidenceRow> rows = repository.findBySubject(subjectId);
        int readable = (int) rows.stream().filter(r -> decrypt(subject, r) != null).count();
        return new LockerStatus(subjectId, rows.size(), readable);
    }

    /** null once her key is destroyed. */
    private String decrypt(Subject subject, EvidenceRow row) {
        byte[] key = null;
        try {
            key = keyVault.unwrapDataKey(subject.keyName(), row.wrappedDek());
            byte[] plain = EnvelopeCipher.decrypt(key, row.ciphertext(), aad(row.id(), row.subjectId()));
            return new String(plain, StandardCharsets.UTF_8);
        } catch (KeyShreddedException e) {
            return null;
        } finally {
            if (key != null) {
                Arrays.fill(key, (byte) 0);
            }
        }
    }

    /** Binds each ciphertext to its row and person, like personal records. */
    static byte[] aad(UUID id, UUID subjectId) {
        return (id + "|" + subjectId + "|evidence").getBytes(StandardCharsets.UTF_8);
    }
}
