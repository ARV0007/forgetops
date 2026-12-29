package com.forgetops.notary;

import com.forgetops.common.SharedRun;
import com.forgetops.notary.NotaryModel.Audit;
import com.forgetops.notary.NotaryModel.Consistency;
import com.forgetops.notary.NotaryModel.LogEntry;
import com.forgetops.notary.NotaryModel.NotaryKey;
import com.forgetops.notary.NotaryModel.NotarySummary;
import com.forgetops.notary.NotaryModel.PublicLog;
import com.forgetops.notary.NotaryModel.Receipt;
import com.forgetops.notary.NotaryModel.TreeHead;
import com.forgetops.notary.NotarySigner.Signed;
import com.forgetops.score.CertificateRepository;
import com.forgetops.score.ScoreModel.Certificate;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Day 14: makes a certificate hard to forge and hard to quietly take back.
 *
 *  1. SIGN    Ed25519 over the certificate body's exact bytes. Only the Notary's key can do that.
 *  2. LOG     append "{body sha256}.{signature}" to an append-only Merkle log.
 *  3. HEAD    sign the log's new size and root hash.
 *
 * A signature alone would let the company issue a second, nicer certificate, or deny an embarrassing one.
 * In the log, every certificate has a position, and anyone holding an old signed head can demand proof
 * that the log only grew since (consistency).
 *
 * What this can't do alone: if the company controls both the database and the key, it could rebuild a whole
 * new log. Then every head anyone saved earlier stops matching, so the protection is as good as the heads
 * kept outside. That's why heads are small, signed, and handed out with every receipt.
 */
@Service
public class Notary {

    static final String RECEIPT_FORMAT = "forgetops-receipt/1";
    private static final Logger log = LoggerFactory.getLogger(Notary.class);

    private final NotarySigner signer;
    private final NotaryRepository repo;
    private final CertificateRepository certificates;
    private final SharedRun<UUID, NotarySummary> together = new SharedRun<>(100, this::notarize);

    public Notary(NotarySigner signer, NotaryRepository repo, CertificateRepository certificates) {
        this.signer = signer;
        this.repo = repo;
        this.certificates = certificates;
    }

    /** Idempotent: a certificate is signed once and logged once, however often this runs. */
    public NotarySummary notarize(UUID certificateId) {
        return together.submit(certificateId);
    }

    /**
     * Day 19: everyone who is waiting is logged in one go, under one new signed head. Before, each of them held a
     * database connection while waiting for the lock, and a rush of certificates used up all connections.
     */
    private List<NotarySummary> notarize(List<UUID> ids) {
        return repo.exclusively(() -> {
            List<LogEntry> entries = new ArrayList<>(repo.entries());
            Map<UUID, LogEntry> logged = new HashMap<>();
            entries.forEach(e -> logged.put(e.certificateId(), e));
            int before = entries.size();
            Map<UUID, String> keyIds = new HashMap<>();
            for (UUID id : ids) {
                Certificate c = certificates.find(id).orElseThrow(() -> new NoSuchCertificate(id));
                if (logged.containsKey(id)) {
                    keyIds.putIfAbsent(id, c.keyId());
                    continue;
                }
                if (!sha256(c.body()).equals(c.bodySha256())) {
                    throw new IllegalStateException("Certificate " + id + " was changed after it was issued; not signing it");
                }
                Signed signed = signer.sign(c.body().getBytes(StandardCharsets.UTF_8));
                remember(signed);
                certificates.sign(id, signed.signature(), signed.keyId());
                String leafInput = leafInput(c.bodySha256(), signed.signature());
                LogEntry entry = new LogEntry(entries.size(), id, leafInput, MerkleTree.hex(MerkleTree.leafHash(leafInput)));
                repo.append(entry);
                entries.add(entry);
                logged.put(id, entry);
                keyIds.put(id, signed.keyId());
            }
            TreeHead head = entries.size() == before ? repo.latestHead().orElseThrow() : signHead(hashes(entries));
            if (entries.size() > before) {
                repo.saveHead(head);
                log.info("{} certificate(s) signed and logged as entries {} to {} (log size {}, root {})", entries.size() - before,
                        before, entries.size() - 1, head.treeSize(), head.rootHash());
            }
            return ids.stream().map(id -> new NotarySummary(id, keyIds.get(id), logged.get(id).index(), head.treeSize(),
                    head.rootHash())).toList();
        });
    }

    /** Certificates issued while the vault was down. Returns how many were signed now. */
    public int notarizePending() {
        List<UUID> pending = certificates.unsigned();
        pending.forEach(this::notarize);
        return pending.size();
    }

    /** Proves one certificate against the latest signed head. */
    public Receipt receipt(UUID certificateId) {
        Certificate c = certificates.find(certificateId).orElseThrow(() -> new NoSuchCertificate(certificateId));
        TreeHead head = repo.latestHead().orElseThrow(() -> new NotLoggedYet(certificateId));
        List<LogEntry> entries = repo.entries().stream().limit(head.treeSize()).toList();
        LogEntry mine = entries.stream().filter(e -> e.certificateId().equals(certificateId)).findFirst()
                .orElseThrow(() -> new NotLoggedYet(certificateId));
        List<String> proof = MerkleTree.inclusionProof((int) mine.index(), hashes(entries)).stream().map(MerkleTree::hex).toList();
        Map<String, NotaryKey> keys = keys();
        return new Receipt(RECEIPT_FORMAT, c.body(), c.bodySha256(), c.signature(), keys.get(c.keyId()), mine.index(),
                mine.leafHash(), proof, head, keys.get(head.keyId()));
    }

    public TreeHead head() {
        return repo.latestHead().orElseThrow(EmptyLog::new);
    }

    /** Proof that the log of size {@code second} still starts with the log of size {@code first}. */
    public Consistency consistency(long first, long second) {
        List<TreeHead> heads = repo.heads();
        TreeHead a = heads.stream().filter(h -> h.treeSize() == first).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("There is no signed head of size " + first));
        TreeHead b = heads.stream().filter(h -> h.treeSize() == second).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("There is no signed head of size " + second));
        if (first > second) {
            throw new IllegalArgumentException("'first' must not be larger than 'second'");
        }
        List<LogEntry> entries = repo.entries();
        if (entries.size() < second) {
            throw new IllegalStateException("The log has fewer entries than its signed head says");
        }
        return new Consistency(a, b, MerkleTree.consistencyProof((int) first, hashes(entries.subList(0, (int) second)))
                .stream().map(MerkleTree::hex).toList(), keys().get(a.keyId()), keys().get(b.keyId()));
    }

    /** Day 15. Never an error for an impossible size: "your log is gone" is an answer the visitor must see. */
    public PublicLog publicLog(long since) {
        if (since < 1) {
            throw new IllegalArgumentException("'since' must be at least 1");
        }
        TreeHead head = repo.latestHead().orElse(null);
        List<LogEntry> entries = head == null ? List.of() : repo.entries().stream().limit(head.treeSize()).toList();
        List<String> proof = since > entries.size() ? null : MerkleTree.consistencyProof((int) since, hashes(entries))
                .stream().map(MerkleTree::hex).toList();
        return new PublicLog(repo.keys(), head, since, proof);
    }

    /**
     * Recompute everything from the stored rows and compare: bodies, hashes, signatures, order, roots, heads.
     * A change made behind the application's back is a problem; one re-signed with some other key is a warning.
     */
    public Audit audit() {
        List<String> problems = new ArrayList<>();
        Map<String, NotaryKey> keys = keys();
        keys.values().stream().filter(k -> !Ed25519.keyId(k.publicKey()).equals(k.keyId()))
                .forEach(k -> problems.add("Key " + k.keyId() + ": its public key was replaced"));
        List<LogEntry> entries = repo.entries();
        Map<UUID, Certificate> byId = certificates.all().stream()
                .collect(Collectors.toMap(Certificate::id, Function.identity()));
        Set<UUID> logged = new HashSet<>();
        List<byte[]> leaves = new ArrayList<>();
        for (int i = 0; i < entries.size(); i++) {
            LogEntry e = entries.get(i);
            logged.add(e.certificateId());
            if (e.index() != i) {
                problems.add("Entry " + i + " is missing (found entry " + e.index() + " in its place)");
            }
            byte[] leaf = MerkleTree.leafHash(e.leafInput());
            leaves.add(leaf);                                   // recomputed, not trusted from the row
            if (!MerkleTree.hex(leaf).equals(e.leafHash())) {
                problems.add("Entry " + e.index() + ": the stored hash does not match its content");
            }
            Certificate c = byId.get(e.certificateId());
            if (c == null) {
                problems.add("Entry " + e.index() + ": its certificate " + e.certificateId() + " is gone");
                continue;
            }
            if (!sha256(c.body()).equals(c.bodySha256())) {
                problems.add("Certificate " + c.id() + ": the body was changed (hash does not match)");
            }
            if (!signedBy(keys, c.keyId(), c.body(), c.signature())) {
                problems.add("Certificate " + c.id() + ": the signature does not match the body");
            }
            if (!leafInput(sha256(c.body()), c.signature()).equals(e.leafInput())) {
                problems.add("Certificate " + c.id() + ": not the one that was logged as entry " + e.index());
            }
        }
        int unsigned = 0;
        for (Certificate c : byId.values()) {
            if (c.signature() == null) {
                unsigned++;
            } else if (!logged.contains(c.id())) {
                problems.add("Certificate " + c.id() + ": signed but not in the log");
            }
        }
        List<TreeHead> heads = repo.heads();
        for (TreeHead h : heads) {
            if (!note(h.treeSize(), h.rootHash(), h.signedAt()).equals(h.note()) || !signedBy(keys, h.keyId(), h.note(), h.signature())) {
                problems.add("Head " + h.treeSize() + ": the signature does not match");
            }
            if (h.treeSize() > leaves.size()) {
                problems.add("Head " + h.treeSize() + ": the log now has only " + leaves.size() + " entries");
            } else if (!MerkleTree.hex(MerkleTree.root(leaves.subList(0, (int) h.treeSize()))).equals(h.rootHash())) {
                problems.add("Head " + h.treeSize() + ": the log's entries no longer give this root");
            }
        }
        if (!entries.isEmpty() && (heads.isEmpty() || heads.getLast().treeSize() != entries.size())) {
            problems.add("The newest entries are not covered by a signed head");
        }
        List<String> warnings = entries.isEmpty() ? List.of() : foreignKeys(byId.values(), heads);
        if (!problems.isEmpty()) {
            log.error("Notary audit found {} problem(s): {}", problems.size(), problems);
        }
        return new Audit(problems.isEmpty(), entries.size(), heads.size(), unsigned, List.copyOf(problems), warnings,
                heads.isEmpty() ? null : heads.getLast());
    }

    /** The database can't vouch for its own keys, so ask the vault which one is really the Notary's. */
    private List<String> foreignKeys(Collection<Certificate> certificates, List<TreeHead> heads) {
        String vault;
        try {
            vault = signer.currentKeyId();
        } catch (RuntimeException e) {
            return List.of("The key vault did not answer, so nobody confirmed whose key signed this log");
        }
        Map<String, Integer> others = new TreeMap<>();
        Stream.concat(certificates.stream().map(Certificate::keyId), heads.stream().map(TreeHead::keyId))
                .filter(k -> k != null && !k.equals(vault)).forEach(k -> others.merge(k, 1, Integer::sum));
        return others.entrySet().stream().map(e -> e.getValue() + " signature(s) by " + e.getKey()
                + ", which is not the vault's current key " + vault).toList();
    }

    private TreeHead signHead(List<byte[]> leaves) {
        String root = MerkleTree.hex(MerkleTree.root(leaves));
        String at = now();
        String note = note(leaves.size(), root, at);
        Signed signed = signer.sign(note.getBytes(StandardCharsets.UTF_8));
        remember(signed);
        return new TreeHead(leaves.size(), root, at, note, signed.signature(), signed.keyId());
    }

    /** Public keys are kept for ever: certificates signed by a retired key must stay checkable. */
    private void remember(Signed signed) {
        repo.saveKey(new NotaryKey(signed.keyId(), "Ed25519", signed.publicKey(), now()));
    }

    private Map<String, NotaryKey> keys() {
        Map<String, NotaryKey> out = new HashMap<>();
        repo.keys().forEach(k -> out.put(k.keyId(), k));
        return out;
    }

    private static boolean signedBy(Map<String, NotaryKey> keys, String keyId, String text, String signature) {
        NotaryKey key = keyId == null ? null : keys.get(keyId);
        return key != null && signature != null
                && Ed25519.verify(key.publicKey(), text.getBytes(StandardCharsets.UTF_8), signature);
    }

    /** The first line says what is signed, so a head can never be mistaken for a certificate (which starts with "{"). */
    static String note(long size, String root, String signedAt) {
        return "forgetops-log/1\n" + size + "\n" + root + "\n" + signedAt + "\n";
    }

    static String leafInput(String bodySha256, String signature) {
        return bodySha256 + "." + signature;
    }

    private static List<byte[]> hashes(List<LogEntry> entries) {
        return entries.stream().map(e -> MerkleTree.unhex(e.leafHash())).collect(Collectors.toCollection(ArrayList::new));
    }

    private static String now() {
        return Instant.now().truncatedTo(ChronoUnit.SECONDS).toString();
    }

    static String sha256(String text) {
        try {
            return MerkleTree.hex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    public static class NoSuchCertificate extends RuntimeException {
        public NoSuchCertificate(UUID id) {
            super("No certificate " + id);
        }
    }

    public static class EmptyLog extends RuntimeException {
        public EmptyLog() {
            super("The transparency log is empty");
        }
    }

    public static class NotLoggedYet extends RuntimeException {
        public NotLoggedYet(UUID id) {
            super("Certificate " + id + " is not signed yet; an admin can run POST /api/v1/log/pending");
        }
    }
}
