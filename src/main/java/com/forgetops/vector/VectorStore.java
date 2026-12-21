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
     * @param softDeleted       points removed through the normal delete API first
     * @param pointsCopied      points that survived and were copied into the new physical collection
     * @param snapshotsDeleted  backups that held the removed points and had to go
     * @param replacementSnapshot a fresh, clean backup taken afterwards (null if none were deleted)
     */
    record PurgeReport(String collection, String oldPhysical, String newPhysical, int softDeleted,
                       long pointsCopied, List<String> snapshotsDeleted, String replacementSnapshot) {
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
    PurgeReport purge(String collection, Collection<UUID> ids);

    /** Take a backup (snapshot). Returns its name. */
    String snapshot(String collection);

    List<String> listSnapshots(String collection);
}
