package com.forgetops.notary;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.IntStream;

import static com.forgetops.notary.MerkleTree.hex;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Day 14: the tree must be the standard one, and every proof must work and break when it should. */
class MerkleTreeTest {

    /** The test data of the Certificate Transparency project, published with its roots. */
    private static final List<byte[]> CT = java.util.stream.Stream.of("", "00", "10", "2021", "3031", "40414243",
            "5051525354555657", "606162636465666768696a6b6c6d6e6f")
            .map(h -> MerkleTree.leafHash(new String(MerkleTree.unhex(h), java.nio.charset.StandardCharsets.UTF_8))).toList();

    @Test
    void theRootsAreTheOnesTheStandardExpects() {
        assertThat(hex(MerkleTree.root(List.of()))).isEqualTo("e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855");
        assertThat(hex(MerkleTree.root(CT.subList(0, 1)))).isEqualTo("6e340b9cffb37a989ca544e6bb780a2c78901d3fb33738768511a30617afa01d");
        assertThat(hex(MerkleTree.root(CT.subList(0, 2)))).isEqualTo("fac54203e7cc696cf0dfcb42c92a1d9dbaf70ad9e621f4bd8d98662f00e3c125");
        assertThat(hex(MerkleTree.root(CT.subList(0, 7)))).isEqualTo("ddb89be403809e325750d3d263cd78929c2942b7942a34b77e122c9594a74c8c");
        assertThat(hex(MerkleTree.root(CT))).isEqualTo("5dc9da79a70659a9ad559cb701ded9a2ab9d823aad2f4960cfe370eff4604328");
    }

    @Test
    void everyEntryOfEveryLogUpTo33IsProvableAndNothingElseIs() {
        for (int n = 1; n <= 33; n++) {
            List<byte[]> leaves = leaves(n);
            byte[] root = MerkleTree.root(leaves);
            for (int i = 0; i < n; i++) {
                List<byte[]> proof = MerkleTree.inclusionProof(i, leaves);
                assertThat(MerkleTree.verifyInclusion(i, n, leaves.get(i), proof, root)).as("%d of %d", i, n).isTrue();
                assertThat(MerkleTree.verifyInclusion(i, n, MerkleTree.leafHash("forged"), proof, root)).isFalse();
                assertThat(MerkleTree.verifyInclusion((i + 1) % n, n, leaves.get(i), proof, root)).as("wrong place").isEqualTo(n == 1);
                assertThat(MerkleTree.verifyInclusion(i, n, leaves.get(i), proof, MerkleTree.leafHash("other root"))).isFalse();
            }
        }
        assertThatThrownBy(() -> MerkleTree.inclusionProof(3, leaves(3))).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void everyOlderLogIsAPrefixAndARewrittenOneIsNot() {
        for (int n = 1; n <= 33; n++) {
            List<byte[]> leaves = leaves(n);
            byte[] root = MerkleTree.root(leaves);
            for (int m = 1; m <= n; m++) {
                byte[] old = MerkleTree.root(leaves.subList(0, m));
                List<byte[]> proof = MerkleTree.consistencyProof(m, leaves);
                assertThat(MerkleTree.verifyConsistency(m, n, old, root, proof)).as("%d -> %d", m, n).isTrue();

                List<byte[]> rewritten = new ArrayList<>(leaves);
                rewritten.set(m - 1, MerkleTree.leafHash("history, improved"));
                assertThat(MerkleTree.verifyConsistency(m, n, old, MerkleTree.root(rewritten),
                        MerkleTree.consistencyProof(m, rewritten))).as("rewritten %d -> %d", m, n).isFalse();
            }
        }
    }

    private static List<byte[]> leaves(int n) {
        return IntStream.range(0, n).mapToObj(i -> MerkleTree.leafHash("entry " + i)).toList();
    }
}
