package com.forgetops.keyaudit;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.forgetops.keyaudit.KeyIncident.Kind;
import com.forgetops.keyvault.KeyVault;
import com.forgetops.subject.Subject;
import com.forgetops.subject.SubjectService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * Day 20: does the key vault still agree with what we promised?
 *
 * A vault that survives a restart has backups, and a backup remembers keys that were destroyed later. Restore one,
 * and everybody who was forgotten since then is readable again, while their certificates say the opposite. The
 * database is the memory of what was promised, so it decides:
 *
 *  - SHREDDED in our records, key exists  -> RESURRECTED: destroy it again (that was already decided and approved)
 *  - ACTIVE in our records, no key        -> LOST: nobody can undo that; tell a human loudly
 *
 * It runs at startup, every few minutes, and whenever an admin asks.
 */
@Service
public class KeyAudit {

    private static final Logger log = LoggerFactory.getLogger(KeyAudit.class);

    /** strangers: keys that belong to nobody we know. Only counted: a registration may be under way. */
    public record Report(Instant checkedAt, int people, int keys, List<UUID> destroyedAgain, List<UUID> stillThere,
                         List<UUID> lost, int strangers) {
        @JsonProperty                              // a method of a record is not in the JSON by itself
        public boolean ok() {
            return destroyedAgain.isEmpty() && stillThere.isEmpty() && lost.isEmpty();
        }
    }

    private final SubjectService subjects;
    private final KeyVault vault;
    private final KeyIncidentRepository incidents;

    public KeyAudit(SubjectService subjects, KeyVault vault, KeyIncidentRepository incidents) {
        this.subjects = subjects;
        this.vault = vault;
        this.incidents = incidents;
    }

    public synchronized Report run() {
        // People first, keys second: whoever registers in between has a key, so nobody is called lost by mistake.
        List<Subject> people = subjects.list();
        Set<String> keys = vault.keyNames(SubjectService.KEY_PREFIX);
        Set<String> strangers = new HashSet<>(keys);
        List<UUID> destroyedAgain = new ArrayList<>();
        List<UUID> stillThere = new ArrayList<>();
        List<UUID> lost = new ArrayList<>();
        for (Subject s : people) {
            boolean exists = keys.contains(s.keyName());
            strangers.remove(s.keyName());
            if (s.hasBeenShredded() && exists) {
                (destroyAgain(s) ? destroyedAgain : stillThere).add(s.id());
            } else if (!s.hasBeenShredded() && !exists && reallyLost(s)) {
                lost.add(s.id());
            }
        }
        Set<UUID> stillLost = Set.copyOf(lost);
        incidents.openSubjects(Kind.LOST).stream().filter(id -> !stillLost.contains(id))
                .forEach(id -> incidents.resolve(Kind.LOST, id));            // the right backup came back
        Report report = new Report(Instant.now(), people.size(), keys.size(), destroyedAgain, stillThere, lost, strangers.size());
        if (report.ok()) {
            log.info("Key audit: {} people, {} keys, everything as promised", people.size(), keys.size());
        }
        return report;
    }

    public List<KeyIncident> incidents() {
        return incidents.latest();
    }

    private boolean destroyAgain(Subject s) {
        incidents.open(Kind.RESURRECTED, s.id(), "The key was destroyed on " + s.shreddedAt()
                + " and was back in the vault. Was an old backup restored?");
        vault.destroyKey(s.keyName());
        if (vault.keyExists(s.keyName())) {
            log.error("KEY RESURRECTED: the key of {} is back in the vault and could NOT be destroyed again", s.id());
            return false;
        }
        incidents.resolve(Kind.RESURRECTED, s.id());
        log.error("KEY RESURRECTED: the key of {} was back in the vault (an old backup?). Destroyed again", s.id());
        return true;
    }

    /** Look again: she may have been forgotten properly while we were counting. */
    private boolean reallyLost(Subject s) {
        if (vault.keyExists(s.keyName()) || subjects.get(s.id()).hasBeenShredded()) {
            return false;
        }
        // Her erasure destroys the key a moment before it writes that down.
        try {
            Thread.sleep(GRACE_MS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
        if (subjects.get(s.id()).hasBeenShredded()) {
            return false;
        }
        if (incidents.open(Kind.LOST, s.id(), "She did not ask to be forgotten, but her key is not in the vault. "
                + "Was an old backup of the vault, or of the database, restored?")) {
            log.error("KEY LOST: {} did not ask to be forgotten, but her key is gone. Her data can't be read", s.id());
        }
        return true;
    }

    private static final long GRACE_MS = 500;
}
