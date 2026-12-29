package com.forgetops.vector;

import com.forgetops.testsupport.FakeQdrant;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Same package as QdrantVectorStore, so it can reach the package-private helper. */
class QdrantVectorStoreTest {

    private static final String C = "support_chunks";
    private static final float[] V = {1, 0};

    private FakeQdrant qdrant;
    private QdrantVectorStore store;
    private final UUID priya = UUID.randomUUID();
    private final UUID rahul = UUID.randomUUID();

    @BeforeEach
    void setUp() throws Exception {
        qdrant = new FakeQdrant();
        store = new QdrantVectorStore(qdrant.url());
        store.ensureCollection(C, 2);
        store.upsert(C, priya, V, Map.of("text", "Priya, 98765 43210"));
        store.upsert(C, rahul, V, Map.of("text", "Rahul"));
    }

    @AfterEach
    void tearDown() {
        qdrant.close();
    }

    @Test
    void versionNamesCountUp() {
        assertThat(QdrantVectorStore.nextVersion("support_chunks", "support_chunks__v1")).isEqualTo("support_chunks__v2");
        assertThat(QdrantVectorStore.nextVersion("support_chunks", "support_chunks__v9")).isEqualTo("support_chunks__v10");
    }

    @Test
    void aCollectionWithoutAVersionStartsAtTwo() {
        assertThat(QdrantVectorStore.nextVersion("x", "legacy")).isEqualTo("x__v2");
    }

    @Test
    void aPurgeLeavesOneVersionWithoutHer() {
        store.purge(C, List.of(priya));

        assertThat(qdrant.collections).containsOnlyKeys(C + "__v2");
        assertThat(qdrant.collections.get(C + "__v2")).containsOnlyKeys(rahul.toString());
    }

    // ---------------------------------------------------------------- Day 19

    /** The bug: she was deleted from the old version first, so after a failure the retry believed she was gone. */
    @Test
    void ifTheRebuildFailsSheIsStillVisibleSoTheRetryKnowsItIsNotDone() {
        qdrant.before = r -> {
            if (r.equals("PUT /collections/" + C + "__v2/points")) {
                throw new IllegalStateException("disk full");
            }
        };
        assertThatThrownBy(() -> store.purge(C, List.of(priya)));
        assertThat(store.retrieve(C, List.of(priya))).hasSize(1);

        qdrant.before = r -> { };
        store.purge(C, List.of(priya));                          // the half-built v2 doesn't get in the way

        assertThat(qdrant.collections).containsOnlyKeys(C + "__v2");
        assertThat(qdrant.collections.get(C + "__v2")).containsOnlyKeys(rahul.toString());
    }

    /** A crash right after the swap leaves the old version, with her in it. */
    @Test
    void anOldVersionLeftBehindIsDropped() {
        AtomicBoolean dead = new AtomicBoolean();
        qdrant.before = r -> {
            if (r.equals("POST /collections/aliases")) {
                dead.set(true);
            } else if (dead.get()) {
                throw new IllegalStateException("the app is dead");
            }
        };
        assertThatThrownBy(() -> store.purge(C, List.of(priya)));
        qdrant.before = r -> { };
        assertThat(qdrant.collections).containsOnlyKeys(C + "__v1", C + "__v2");
        assertThat(store.retrieve(C, List.of(priya))).isEmpty();             // the API says she is gone; v1 disagrees

        assertThat(store.dropLeftovers(C)).isEqualTo(1);

        assertThat(qdrant.collections).containsOnlyKeys(C + "__v2");
        assertThat(store.dropLeftovers(C)).isZero();
    }

    @Test
    void whoeverWritesDuringTheCopyIsNotLost() {
        UUID zara = UUID.randomUUID();
        qdrant.before = r -> {
            if (r.equals("POST /collections/aliases")) {                     // after the copy, just before the swap
                qdrant.collections.get(C + "__v1").put(zara.toString(),
                        Map.of("id", zara.toString(), "vector", List.of(1, 0), "payload", Map.of("text", "Zara")));
            }
        };

        store.purge(C, List.of(priya));

        assertThat(store.retrieve(C, List.of(zara, rahul, priya))).extracting(VectorStore.Hit::id)
                .containsExactlyInAnyOrder(zara, rahul);
    }

    @Test
    void twoFirstCustomersAtTheSameMomentBothWork() {
        qdrant.collections.clear();
        qdrant.aliases.clear();
        AtomicBoolean once = new AtomicBoolean();
        qdrant.before = r -> {
            if (r.equals("PUT /collections/" + C + "__v1") && once.compareAndSet(false, true)) {
                qdrant.collections.put(C + "__v1", new java.util.TreeMap<>());       // the other one was faster
            }
        };

        store.ensureCollection(C, 2);
        store.upsert(C, rahul, V, Map.of("text", "Rahul"));

        assertThat(store.count(C)).isEqualTo(1);
    }

    @Test
    void otherCollectionsAreNotLeftovers() {
        qdrant.collections.put("support_chunks_other__v1", new java.util.TreeMap<>());
        qdrant.collections.put("notes", new java.util.TreeMap<>());

        store.purge(C, List.of(priya));

        assertThat(qdrant.collections).containsOnlyKeys(C + "__v2", "support_chunks_other__v1", "notes");
    }
}
