package com.forgetops.notary;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;

/**
 * Day 14: the Merkle tree of a transparency log, exactly as RFC 9162 section 2.1 defines it (Certificate
 * Transparency uses the same one, so any standard verifier can check our proofs).
 *
 *   leaf  = SHA-256(0x00 || data)        node = SHA-256(0x01 || left || right)
 *
 * The two prefixes keep a node from being passed off as a leaf. One root hash commits to every leaf and
 * its position: change, remove or swap any entry and the root changes.
 *
 *   inclusion proof    "entry 5 is in the tree of size 9"   (about log2(9) hashes, not all 9 entries)
 *   consistency proof  "the tree of size 9 starts with the tree of size 6": nothing old was rewritten
 *
 * Pure functions over 32-byte hashes.
 */
public final class MerkleTree {

    private MerkleTree() {
    }

    public static byte[] leafHash(String data) {
        MessageDigest d = sha256();
        d.update((byte) 0);
        return d.digest(data.getBytes(StandardCharsets.UTF_8));
    }

    static byte[] nodeHash(byte[] left, byte[] right) {
        MessageDigest d = sha256();
        d.update((byte) 1);
        d.update(left);
        return d.digest(right);
    }

    /** The root of these leaf hashes. The empty tree's root is SHA-256 of nothing. */
    public static byte[] root(List<byte[]> leaves) {
        if (leaves.isEmpty()) {
            return sha256().digest();
        }
        if (leaves.size() == 1) {
            return leaves.getFirst();
        }
        int k = split(leaves.size());
        return nodeHash(root(leaves.subList(0, k)), root(leaves.subList(k, leaves.size())));
    }

    public static List<byte[]> inclusionProof(int index, List<byte[]> leaves) {
        if (index < 0 || index >= leaves.size()) {
            throw new IllegalArgumentException("No entry " + index + " in a log of " + leaves.size());
        }
        List<byte[]> path = new ArrayList<>();
        path(index, leaves, path);
        return path;
    }

    private static void path(int index, List<byte[]> leaves, List<byte[]> out) {
        int n = leaves.size();
        if (n == 1) {
            return;
        }
        int k = split(n);
        if (index < k) {
            path(index, leaves.subList(0, k), out);
            out.add(root(leaves.subList(k, n)));
        } else {
            path(index - k, leaves.subList(k, n), out);
            out.add(root(leaves.subList(0, k)));
        }
    }

    /** Proof that the first {@code first} leaves of this tree are exactly the older tree of that size. */
    public static List<byte[]> consistencyProof(int first, List<byte[]> leaves) {
        if (first < 1 || first > leaves.size()) {
            throw new IllegalArgumentException("The older size must be between 1 and " + leaves.size());
        }
        List<byte[]> out = new ArrayList<>();
        if (first < leaves.size()) {
            subproof(first, leaves, true, out);
        }
        return out;
    }

    private static void subproof(int m, List<byte[]> leaves, boolean complete, List<byte[]> out) {
        int n = leaves.size();
        if (m == n) {
            if (!complete) {
                out.add(root(leaves));
            }
            return;
        }
        int k = split(n);
        if (m <= k) {
            subproof(m, leaves.subList(0, k), complete, out);
            out.add(root(leaves.subList(k, n)));
        } else {
            subproof(m - k, leaves.subList(k, n), false, out);
            out.add(root(leaves.subList(0, k)));
        }
    }

    /** RFC 9162, 2.1.3.2. */
    public static boolean verifyInclusion(long index, long size, byte[] leaf, List<byte[]> proof, byte[] root) {
        if (index < 0 || index >= size) {
            return false;
        }
        long fn = index;
        long sn = size - 1;
        byte[] r = leaf;
        for (byte[] p : proof) {
            if (sn == 0) {
                return false;
            }
            if ((fn & 1) == 1 || fn == sn) {
                r = nodeHash(p, r);
                while ((fn & 1) == 0 && fn != 0) {
                    fn >>= 1;
                    sn >>= 1;
                }
            } else {
                r = nodeHash(r, p);
            }
            fn >>= 1;
            sn >>= 1;
        }
        return sn == 0 && Arrays.equals(r, root);
    }

    /** RFC 9162, 2.1.4.2. */
    public static boolean verifyConsistency(long first, long second, byte[] firstRoot, byte[] secondRoot,
                                            List<byte[]> proof) {
        if (first < 1 || first > second) {
            return false;
        }
        if (first == second) {
            return proof.isEmpty() && Arrays.equals(firstRoot, secondRoot);
        }
        List<byte[]> path = new ArrayList<>(proof);
        if (Long.bitCount(first) == 1) {
            path.addFirst(firstRoot);
        }
        if (path.isEmpty()) {
            return false;
        }
        long fn = first - 1;
        long sn = second - 1;
        while ((fn & 1) == 1) {
            fn >>= 1;
            sn >>= 1;
        }
        byte[] fr = path.getFirst();
        byte[] sr = path.getFirst();
        for (byte[] c : path.subList(1, path.size())) {
            if (sn == 0) {
                return false;
            }
            if ((fn & 1) == 1 || fn == sn) {
                fr = nodeHash(c, fr);
                sr = nodeHash(c, sr);
                while ((fn & 1) == 0 && fn != 0) {
                    fn >>= 1;
                    sn >>= 1;
                }
            } else {
                sr = nodeHash(sr, c);
            }
            fn >>= 1;
            sn >>= 1;
        }
        return sn == 0 && Arrays.equals(fr, firstRoot) && Arrays.equals(sr, secondRoot);
    }

    /** The largest power of two smaller than n. */
    private static int split(int n) {
        return Integer.highestOneBit(n - 1);
    }

    public static String hex(byte[] bytes) {
        return HexFormat.of().formatHex(bytes);
    }

    public static byte[] unhex(String hex) {
        return HexFormat.of().parseHex(hex);
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
