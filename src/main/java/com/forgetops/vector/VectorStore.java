package com.forgetops.vector;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/** A vector database. Qdrant in the app; an in-memory version in tests. */
public interface VectorStore {

    record Hit(UUID id, double score, Map<String, Object> payload) {
    }

    /** Create the collection if it does not exist yet. */
    void ensureCollection(String collection, int dimension);

    void upsert(String collection, UUID id, float[] vector, Map<String, Object> payload);

    /** Nearest neighbours by cosine similarity. Empty if the collection does not exist yet. */
    List<Hit> search(String collection, float[] vector, int limit);

    /** Points whose payload has key == value (no vector needed). */
    List<Hit> findByPayload(String collection, String key, String value, int limit);

    long count(String collection);
}
