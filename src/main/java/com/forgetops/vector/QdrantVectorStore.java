package com.forgetops.vector;

import org.springframework.http.MediaType;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Qdrant over its REST API (http://localhost:6343 here).
 *  GET  /collections/{c}                does it exist?
 *  PUT  /collections/{c}                create (size + cosine distance)
 *  PUT  /collections/{c}/points         upsert
 *  POST /collections/{c}/points/query   nearest neighbours
 *  POST /collections/{c}/points/scroll  filter by payload
 *  POST /collections/{c}/points/count   how many points
 */
public class QdrantVectorStore implements VectorStore {

    private final RestClient http;
    private final Set<String> knownCollections = ConcurrentHashMap.newKeySet();

    public QdrantVectorStore(String baseUrl) {
        this.http = RestClient.builder().baseUrl(baseUrl).build();
    }

    @Override
    public void ensureCollection(String collection, int dimension) {
        if (knownCollections.contains(collection) || exists(collection)) {
            knownCollections.add(collection);
            return;
        }
        http.put().uri("/collections/{c}", collection)
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of("vectors", Map.of("size", dimension, "distance", "Cosine")))
                .retrieve()
                .toBodilessEntity();
        knownCollections.add(collection);
    }

    @Override
    public void upsert(String collection, UUID id, float[] vector, Map<String, Object> payload) {
        Map<String, Object> point = Map.of("id", id.toString(), "vector", toList(vector), "payload", payload);
        http.put().uri("/collections/{c}/points?wait=true", collection)
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of("points", List.of(point)))
                .retrieve()
                .toBodilessEntity();
    }

    @Override
    public List<Hit> search(String collection, float[] vector, int limit) {
        if (!exists(collection)) {
            return List.of();
        }
        Map<String, Object> result = result(http.post().uri("/collections/{c}/points/query", collection)
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of("query", toList(vector), "limit", limit, "with_payload", true))
                .retrieve()
                .body(Map.class));
        return hits(result.get("points"));
    }

    @Override
    public List<Hit> findByPayload(String collection, String key, String value, int limit) {
        if (!exists(collection)) {
            return List.of();
        }
        Map<String, Object> filter = Map.of("must", List.of(Map.of("key", key, "match", Map.of("value", value))));
        Map<String, Object> result = result(http.post().uri("/collections/{c}/points/scroll", collection)
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of("filter", filter, "limit", limit, "with_payload", true))
                .retrieve()
                .body(Map.class));
        return hits(result.get("points"));
    }

    @Override
    public long count(String collection) {
        if (!exists(collection)) {
            return 0;
        }
        Map<String, Object> result = result(http.post().uri("/collections/{c}/points/count", collection)
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of("exact", true))
                .retrieve()
                .body(Map.class));
        return ((Number) result.get("count")).longValue();
    }

    private boolean exists(String collection) {
        try {
            http.get().uri("/collections/{c}", collection).retrieve().toBodilessEntity();
            return true;
        } catch (HttpClientErrorException.NotFound e) {
            return false;
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> result(Map<?, ?> response) {
        if (response == null || !(response.get("result") instanceof Map<?, ?> result)) {
            throw new IllegalStateException("Qdrant returned no result");
        }
        return (Map<String, Object>) result;
    }

    @SuppressWarnings("unchecked")
    private static List<Hit> hits(Object points) {
        List<Hit> out = new ArrayList<>();
        if (points instanceof List<?> list) {
            for (Object o : list) {
                Map<String, Object> p = (Map<String, Object>) o;
                Object score = p.get("score");
                Object payload = p.get("payload");
                out.add(new Hit(UUID.fromString(p.get("id").toString()),
                        score instanceof Number n ? n.doubleValue() : 1.0,
                        payload instanceof Map<?, ?> m ? (Map<String, Object>) m : Map.of()));
            }
        }
        return out;
    }

    private static List<Float> toList(float[] vector) {
        List<Float> list = new ArrayList<>(vector.length);
        for (float v : vector) {
            list.add(v);
        }
        return list;
    }
}
