package com.forgetops.notary;

import java.util.List;
import java.util.UUID;

/** Day 14: the transparency log, its signed heads, and receipts. No personal data anywhere. */
public final class NotaryModel {

    private NotaryModel() {
    }

    /** One line of the log. leafInput: "{body sha256}.{certificate signature}", the bytes that are hashed. */
    public record LogEntry(long index, UUID certificateId, String leafInput, String leafHash) {
    }

    /** "At this size, the log's root was this": the exact signed text (note) and its signature. */
    public record TreeHead(long treeSize, String rootHash, String signedAt, String note, String signature, String keyId) {
    }

    public record NotaryKey(String keyId, String algorithm, String publicKey, String firstUsedAt) {
    }

    /** Goes into Temporal's history and the erasure's status. */
    public record NotarySummary(UUID certificateId, String keyId, long leafIndex, long treeSize, String rootHash) {
    }

    /**
     * Everything needed to check one certificate offline, without asking ForgetOps anything:
     * the certificate and its signature, its place in the log, the path to the root, and the signed root.
     */
    public record Receipt(String format, String certificateBody, String bodySha256, String signature, NotaryKey key,
                          long leafIndex, String leafHash, List<String> inclusionProof, TreeHead head, NotaryKey headKey) {
    }

    /** proof: the older log is a prefix of the newer one (empty when the sizes are equal). */
    public record Consistency(TreeHead first, TreeHead second, List<String> proof, NotaryKey firstKey, NotaryKey secondKey) {
    }

    /**
     * Day 15: what anyone may ask the log, without a key. For someone holding a receipt from when the log had
     * {@code since} entries: the public keys, today's head, and the proof that the log still starts with theirs.
     * proof is null when the log can't have been their log (it is smaller, or empty).
     */
    public record PublicLog(List<NotaryKey> keys, TreeHead head, long since, List<String> proof) {
    }

    /**
     * ok: no problems. Every entry, signature, head and root was recomputed from the stored rows.
     * warnings: signatures by a key the vault doesn't hold (any more). That is normal after a key change, and
     * also what a forger with a key of their own looks like: compare the key id with one saved elsewhere.
     */
    public record Audit(boolean ok, long entries, int heads, int unsignedCertificates, List<String> problems,
                        List<String> warnings, TreeHead latest) {
    }
}
