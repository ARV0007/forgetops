package com.forgetops.vector;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Qdrant over its REST API.
 *
 * Every logical collection (e.g. "support_chunks") is an ALIAS pointing at a physical
 * collection ("support_chunks__v1", "__v2", ...). Normal reads and writes go through the alias.
 * A purge builds the next version without the removed points and swaps the alias in one
 * atomic call, so the application never sees a gap.
 *
 * Why so much work for a delete? Measured on Qdrant 1.20.4 (see docs/notes.md, Day 4):
 * after the normal delete API, the point's payload stays in the write-ahead log and the payload
 * pages, and its vector stays in the vector file. Qdrant only vacuums when 20% of a segment is
 * deleted AND it holds at least 100 vectors, and never rewrites the WAL. Dropping the whole
 * physical collection is what actually removes the files. Snapshots survive even that.
 */
public class QdrantVectorStore implements VectorStore {

    private static final Logger log = LoggerFactory.getLogger(QdrantVectorStore.class);
    private static final Pattern VERSIONED = Pattern.compile("^(.*)__v(\\d+)$");
    private static final int PAGE = 256;

    private final RestClient http;

    public QdrantVectorStore(String baseUrl) {
        this.http = RestClient.builder().baseUrl(baseUrl).build();
    }

    // ---------------------------------------------------------------- everyday operations

    @Override
    public void ensureCollection(String collection, int dimension) {
        if (resolvePhysical(collection) != null) {
            return;
        }
        String physical = collection + "__v1";
        createPhysical(physical, Map.of("size", dimension, "distance", "Cosine"));
        swapAlias(collection, null, physical);
    }

    @Override
    public void upsert(String collection, UUID id, float[] vector, Map<String, Object> payload) {
        upsertPoints(collection, List.of(Map.of("id", id.toString(), "vector", toList(vector), "payload", payload)));
    }

    @Override
    public List<Hit> search(String collection, float[] vector, int limit) {
        if (!exists(collection)) {
            return List.of();
        }
        Map<String, Object> result = result(http.post().uri("/collections/{c}/points/query", collection)
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of("query", toList(vector), "limit", limit, "with_payload", true))
                .retrieve().body(Map.class));
        return hits(result.get("points"));
    }

    @Override
    public List<Hit> findByPayload(String collection, String key, String value, int limit) {
        if (!exists(collection)) {
            return List.of();
        }
        Map<String, Object> filter = Map.of("must", List.of(Map.of("key", key, "match", Map.of("value", value))));
        return hits(scrollPage(collection, Map.of("filter", filter, "limit", limit, "with_payload", true)).get("points"));
    }

    @Override
    public List<Hit> scroll(String collection, int limit) {
        if (!exists(collection)) {
            return List.of();
        }
        return hits(scrollPage(collection, Map.of("limit", limit, "with_payload", true)).get("points"));
    }

    @Override
    public List<Hit> retrieve(String collection, Collection<UUID> ids) {
        if (!exists(collection) || ids.isEmpty()) {
            return List.of();
        }
        Map<?, ?> response = http.post().uri("/collections/{c}/points", collection)
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of("ids", ids.stream().map(UUID::toString).toList(), "with_payload", true))
                .retrieve().body(Map.class);
        return hits(response == null ? null : response.get("result"));
    }

    @Override
    public long count(String collection) {
        if (!exists(collection)) {
            return 0;
        }
        Map<String, Object> result = result(http.post().uri("/collections/{c}/points/count", collection)
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of("exact", true))
                .retrieve().body(Map.class));
        return ((Number) result.get("count")).longValue();
    }

    @Override
    public void delete(String collection, Collection<UUID> ids) {
        if (ids.isEmpty() || !exists(collection)) {
            return;
        }
        http.post().uri("/collections/{c}/points/delete?wait=true", collection)
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of("points", ids.stream().map(UUID::toString).toList()))
                .retrieve().toBodilessEntity();
    }

    @Override
    public String snapshot(String collection) {
        String physical = requirePhysical(collection);
        Map<String, Object> result = result(http.post().uri("/collections/{c}/snapshots", physical)
                .retrieve().body(Map.class));
        return result.get("name").toString();
    }

    @Override
    @SuppressWarnings("unchecked")
    public List<String> listSnapshots(String collection) {
        String physical = resolvePhysical(collection);
        if (physical == null) {
            return List.of();
        }
        Map<?, ?> response = http.get().uri("/collections/{c}/snapshots", physical).retrieve().body(Map.class);
        List<String> names = new ArrayList<>();
        if (response != null && response.get("result") instanceof List<?> list) {
            for (Object o : list) {
                names.add(((Map<String, Object>) o).get("name").toString());
            }
        }
        return names;
    }

    // ---------------------------------------------------------------- the purge

    /**
     * 1. normal delete of the removed AND the repaired points (they vanish from search immediately)
     * 2. create the next physical version with the same vector settings
     * 3. write the repaired points (cleaned text, fresh vector, same id) into the new version
     * 4. copy every other remaining point, with its vector, page by page
     * 5. check the counts match (otherwise abort and leave everything as it was)
     * 6. delete the old version's snapshots (they can't even be listed once it's dropped)
     * 7. swap the alias atomically
     * 8. drop the old physical collection: its segment files and write-ahead log are deleted
     * 9. take a fresh snapshot so the business still has a backup, a clean one
     *
     * If anything fails before step 7, the old collection is untouched and still serving: the rebuild
     * is simply thrown away and the saga retries the whole step.
     */
    @Override
    public PurgeReport purge(String collection, Collection<UUID> ids, Map<UUID, Replacement> repair) {
        String oldPhysical = requirePhysical(collection);
        if (oldPhysical.equals(collection)) {
            throw new IllegalStateException("Collection '" + collection + "' is not behind an alias, so it cannot be rebuilt safely");
        }
        Set<String> removed = new HashSet<>();
        ids.forEach(id -> removed.add(id.toString()));
        repair.keySet().forEach(id -> removed.add(id.toString()));
        List<UUID> leaving = new ArrayList<>(ids);
        leaving.addAll(repair.keySet());

        delete(oldPhysical, leaving);

        String newPhysical = nextVersion(collection, oldPhysical);
        createPhysical(newPhysical, vectorsConfig(oldPhysical));
        if (!repair.isEmpty()) {
            List<Map<String, Object>> repaired = new ArrayList<>();
            repair.forEach((id, r) -> repaired.add(Map.of("id", id.toString(), "vector", toList(r.vector()),
                    "payload", r.payload())));
            upsertPoints(newPhysical, repaired);
        }

        long copied = 0;
        Object offset = null;
        do {
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("limit", PAGE);
            body.put("with_payload", true);
            body.put("with_vector", true);
            if (offset != null) {
                body.put("offset", offset);
            }
            Map<String, Object> page = scrollPage(oldPhysical, body);
            List<Map<String, Object>> points = new ArrayList<>();
            if (page.get("points") instanceof List<?> list) {
                for (Object o : list) {
                    @SuppressWarnings("unchecked") Map<String, Object> p = (Map<String, Object>) o;
                    if (!removed.contains(p.get("id").toString())) {
                        points.add(Map.of("id", p.get("id"), "vector", p.get("vector"),
                                "payload", p.getOrDefault("payload", Map.of())));
                    }
                }
            }
            if (!points.isEmpty()) {
                upsertPoints(newPhysical, points);
                copied += points.size();
            }
            offset = page.get("next_page_offset");
        } while (offset != null);

        long oldCount = count(oldPhysical);
        long newCount = count(newPhysical);
        if (oldCount + repair.size() != newCount) {
            dropPhysical(newPhysical);
            throw new IllegalStateException("Purge aborted: the new version has " + newCount + " points but "
                    + oldCount + " remain in " + oldPhysical + " plus " + repair.size() + " repaired. Nothing was changed.");
        }

        List<String> deletedSnapshots = new ArrayList<>();
        for (String snapshot : listSnapshots(collection)) {
            http.delete().uri("/collections/{c}/snapshots/{s}", oldPhysical, snapshot).retrieve().toBodilessEntity();
            deletedSnapshots.add(snapshot);
        }

        swapAlias(collection, oldPhysical, newPhysical);
        dropPhysical(oldPhysical);

        String replacement = deletedSnapshots.isEmpty() ? null : snapshot(collection);
        log.info("Purged {} and repaired {} point(s) in {}: {} -> {}, {} snapshot(s) replaced", ids.size(),
                repair.size(), collection, oldPhysical, newPhysical, deletedSnapshots.size());
        return new PurgeReport(collection, oldPhysical, newPhysical, leaving.size(), copied, repair.size(),
                deletedSnapshots, replacement);
    }

    /** support_chunks + support_chunks__v3 -> support_chunks__v4 */
    static String nextVersion(String alias, String physical) {
        Matcher m = VERSIONED.matcher(physical);
        int version = m.matches() ? Integer.parseInt(m.group(2)) : 1;
        return alias + "__v" + (version + 1);
    }

    // ---------------------------------------------------------------- plumbing

    /** The physical collection behind a logical name: the alias target, or the name itself, or null. */
    @SuppressWarnings("unchecked")
    String resolvePhysical(String collection) {
        Map<?, ?> response = http.get().uri("/aliases").retrieve().body(Map.class);
        if (response != null && response.get("result") instanceof Map<?, ?> result
                && result.get("aliases") instanceof List<?> aliases) {
            for (Object o : aliases) {
                Map<String, Object> a = (Map<String, Object>) o;
                if (collection.equals(a.get("alias_name"))) {
                    return a.get("collection_name").toString();
                }
            }
        }
        return exists(collection) ? collection : null;
    }

    private String requirePhysical(String collection) {
        String physical = resolvePhysical(collection);
        if (physical == null) {
            throw new IllegalStateException("No Qdrant collection or alias named '" + collection + "'");
        }
        return physical;
    }

    private void createPhysical(String physical, Map<String, Object> vectors) {
        http.put().uri("/collections/{c}", physical)
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of("vectors", vectors))
                .retrieve().toBodilessEntity();
    }

    private void dropPhysical(String physical) {
        http.delete().uri("/collections/{c}", physical).retrieve().toBodilessEntity();
    }

    /** Point the alias at a new collection in ONE request, so there is never a moment without it. */
    private void swapAlias(String alias, String from, String to) {
        List<Map<String, Object>> actions = new ArrayList<>();
        if (from != null) {
            actions.add(Map.of("delete_alias", Map.of("alias_name", alias)));
        }
        actions.add(Map.of("create_alias", Map.of("collection_name", to, "alias_name", alias)));
        http.post().uri("/collections/aliases")
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of("actions", actions))
                .retrieve().toBodilessEntity();
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> vectorsConfig(String physical) {
        Map<String, Object> info = result(http.get().uri("/collections/{c}", physical).retrieve().body(Map.class));
        Map<String, Object> config = (Map<String, Object>) info.get("config");
        Map<String, Object> params = (Map<String, Object>) config.get("params");
        return new HashMap<>((Map<String, Object>) params.get("vectors"));
    }

    private void upsertPoints(String collection, List<Map<String, Object>> points) {
        http.put().uri("/collections/{c}/points?wait=true", collection)
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of("points", points))
                .retrieve().toBodilessEntity();
    }

    private Map<String, Object> scrollPage(String collection, Map<String, Object> body) {
        return result(http.post().uri("/collections/{c}/points/scroll", collection)
                .contentType(MediaType.APPLICATION_JSON)
                .body(body)
                .retrieve().body(Map.class));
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
