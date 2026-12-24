package com.forgetops.forensics;

import com.forgetops.ai.EmbeddingModel;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * The attacker's tool. Given a raw copy of a database's disk (a stolen backup, a decommissioned
 * drive, an insider's tarball), it looks for a person in two ways:
 *
 *  TEXT    the exact bytes of things we know about them (phone number, address)
 *  VECTOR  membership inference: embed a message we suspect they wrote, normalise it the way
 *          Qdrant does for cosine distance, and look for those float32 values in the raw files.
 *          If they are there, the person's message was in the database, even if the text was not.
 *
 * It only ever reads inside forgetops.forensics.evidence-dir; the verify script copies disks there.
 * This is the seed of the Adversary agent (Day 12).
 */
public class GhostScanner {

    private static final Pattern EVIDENCE_NAME = Pattern.compile("[a-z0-9][a-z0-9-]{0,40}");
    private static final int VECTOR_PREFIX = 64;      // compare up to the first 64 dimensions
    private static final float EPSILON = 1e-3f;       // floats survive storage almost exactly
    private static final long MAX_FILE_BYTES = 256L * 1024 * 1024;
    private static final int MAX_FINDINGS = 100;

    public record Finding(String file, String kind, String what, long offset, String preview) {
    }

    public record ScanReport(String evidence, int filesScanned, long bytesScanned, int textFindings,
                             int vectorFindings, List<Finding> findings) {
    }

    private final Path evidenceRoot;
    private final EmbeddingModel embedder;

    public GhostScanner(Path evidenceRoot, EmbeddingModel embedder) {
        this.evidenceRoot = evidenceRoot.toAbsolutePath().normalize();
        this.embedder = embedder;
    }

    public ScanReport scan(String evidence, List<String> needles, String probeText) {
        if (evidence == null || !EVIDENCE_NAME.matcher(evidence).matches()) {
            throw new IllegalArgumentException("Evidence name must be lowercase letters, digits and dashes");
        }
        Path root = evidenceRoot.resolve(evidence).normalize();
        if (!root.startsWith(evidenceRoot) || !Files.isDirectory(root)) {
            throw new IllegalArgumentException("No evidence folder '" + evidence + "'");   // no server path in errors
        }
        float[] probe = probeText == null || probeText.isBlank() ? null : normalise(embedder.embed(probeText));
        List<byte[]> needleBytes = needles == null ? List.of()
                : needles.stream().filter(n -> n != null && !n.isBlank()).map(n -> n.getBytes(StandardCharsets.UTF_8)).toList();

        List<Finding> findings = new ArrayList<>();
        int files = 0;
        long bytes = 0;
        int text = 0;
        int vector = 0;
        try (Stream<Path> walk = Files.walk(root)) {
            // Day S: symlinks are not followed: a link planted in the evidence folder could point anywhere.
            for (Path file : walk.filter(p -> Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS)).sorted().toList()) {
                long size = Files.size(file);
                if (size == 0 || size > MAX_FILE_BYTES) {
                    continue;
                }
                byte[] data = Files.readAllBytes(file);
                files++;
                bytes += data.length;
                String relative = root.relativize(file).toString();
                for (byte[] needle : needleBytes) {
                    int at = indexOf(data, needle);
                    if (at >= 0) {
                        text++;
                        add(findings, new Finding(relative, "TEXT", new String(needle, StandardCharsets.UTF_8), at,
                                preview(data, at, needle.length)));
                    }
                }
                if (probe != null) {
                    long at = findVector(data, probe);
                    if (at >= 0) {
                        vector++;
                        add(findings, new Finding(relative, "VECTOR", "embedding of the probe text", at,
                                "first floats match within " + EPSILON));
                    }
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return new ScanReport(evidence, files, bytes, text, vector, findings);
    }

    private static void add(List<Finding> findings, Finding f) {
        if (findings.size() < MAX_FINDINGS) {
            findings.add(f);
        }
    }

    static int indexOf(byte[] haystack, byte[] needle) {
        outer:
        for (int i = 0; i <= haystack.length - needle.length; i++) {
            for (int j = 0; j < needle.length; j++) {
                if (haystack[i + j] != needle[j]) {
                    continue outer;
                }
            }
            return i;
        }
        return -1;
    }

    /** Slide over the file 4 bytes at a time, reading little-endian float32 like Qdrant's vector files. */
    static long findVector(byte[] data, float[] probe) {
        int k = Math.min(VECTOR_PREFIX, probe.length);
        ByteBuffer buf = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN);
        for (int off = 0; off + k * 4 <= data.length; off += 4) {
            if (Math.abs(buf.getFloat(off) - probe[0]) > EPSILON) {
                continue;
            }
            boolean all = true;
            for (int i = 1; i < k; i++) {
                if (Math.abs(buf.getFloat(off + i * 4) - probe[i]) > EPSILON) {
                    all = false;
                    break;
                }
            }
            if (all) {
                return off;
            }
        }
        return -1;
    }

    /** Qdrant stores cosine vectors normalised to length 1, so the attacker does the same. */
    static float[] normalise(float[] v) {
        double norm = 0;
        for (float x : v) {
            norm += (double) x * x;
        }
        norm = Math.sqrt(norm);
        float[] out = new float[v.length];
        for (int i = 0; i < v.length; i++) {
            out[i] = norm == 0 ? 0f : (float) (v[i] / norm);
        }
        return out;
    }

    private static String preview(byte[] data, int at, int length) {
        int from = Math.max(0, at - 30);
        int to = Math.min(data.length, at + length + 30);
        StringBuilder sb = new StringBuilder();
        for (int i = from; i < to; i++) {
            int b = data[i] & 0xff;
            sb.append(b >= 32 && b < 127 ? (char) b : '.');
        }
        return sb.toString();
    }
}
