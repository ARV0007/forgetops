package com.forgetops.vector;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/** Same package as QdrantVectorStore, so it can reach the package-private helper. */
class QdrantVectorStoreTest {

    @Test
    void versionNamesCountUp() {
        assertThat(QdrantVectorStore.nextVersion("support_chunks", "support_chunks__v1")).isEqualTo("support_chunks__v2");
        assertThat(QdrantVectorStore.nextVersion("support_chunks", "support_chunks__v9")).isEqualTo("support_chunks__v10");
    }

    @Test
    void aCollectionWithoutAVersionStartsAtTwo() {
        assertThat(QdrantVectorStore.nextVersion("x", "legacy")).isEqualTo("x__v2");
    }
}
