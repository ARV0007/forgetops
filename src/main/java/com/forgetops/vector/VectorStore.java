package com.forgetops.vector;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * A vector database. Qdrant in the app; an in-memory version in tests.
 * "collection" is always the LOGICAL name the application uses (in Qdrant: an alias),
 * so a purge can rebuild the physical collection underneath without anyone noticing.
 */
public interface VectorStore {

    record Hit(UUID id, double score, Map<String, Object> payload) {
    }

    /**
     * What a purge did.
     *
     * @param softDeleted       points that did not make it into the new version as they were (removed AND repaired ones)
     * @param pointsCopied      points that survived untouched and were copied into the new physical collection
     * @param pointsRepaired    points written into the new collection with a cleaned text and a fresh vector
     * @param snapshotsDeleted  backups that held the removed points and had to go
     * @param replacementSnapshot a fresh, clean backup taken afterwards (null if none were deleted)
     */
    record PurgeReport(String collection, String oldPhysical, String newPhysical, int softDeleted,
                       long pointsCopied, int pointsRepaired, List<String> snapshotsDeleted,
                       String replacementSnapshot) {
    }

    /**
     * Day 9: a point that must stay, but with a cleaned text. It gets a fresh vector (embedded from the
     * cleaned text) and a new payload, and is written straight into the NEW physical collection during
     * the rebuild. An in-place upsert would leave the old text behind in the old segments and the
     * write-ahead log; the rebuild drops those files, so the old text really is gone.
     */
    record Replacement(float[] vector, Map<String, Object> payload) {
    }

    /** Create the collection if it does not exist yet. */
    void ensureCollection(String collection, int dimension);

    void upsert(String collection, UUID id, float[] vector, Map<String, Object> payload);

    /** Nearest neighbours by cosine similarity. Empty if the collection does not exist yet. */
    List<Hit> search(String collection, float[] vector, int limit);

    /** Points whose payload has key == value (no vector needed). */
    List<Hit> findByPayload(String collection, String key, String value, int limit);

    /** Up to {@code limit} points with their payloads. */
    List<Hit> scroll(String collection, int limit);

    /** The given points, if the API still returns them. */
    List<Hit> retrieve(String collection, Collection<UUID> ids);

    long count(String collection);

    /** The normal delete API. Fast, and the points vanish from search... but maybe not from disk. */
    void delete(String collection, Collection<UUID> ids);

    /** Remove the points so that no file on disk, and no backup, still holds them. */
    default PurgeReport purge(String collection, Collection<UUID> ids) {
        return purge(collection, ids, Map.of());
    }

    /**
     * One rebuild that removes some points and replaces others with cleaned versions (same id).
     * Afterwards no file and no backup holds the removed points or the old versions of the repaired ones.
     */
    PurgeReport purge(String collection, Collection<UUID> remove, Map<UUID, Replacement> repair);

    /**
     * Day 19: delete what a rebuild left behind when it died half-way (it may still hold people who were purged).
     * Returns how many leftovers there were. Never call it while a purge of the same collection is running.
     */
    default int dropLeftovers(String collection) {
        return 0;
    }

    /** Take a backup (snapshot). Returns its name. */
    String snapshot(String collection);

    List<String> listSnapshots(String collection);
}
