package com.forgetops.erasure;

import com.forgetops.ai.EmbeddingModel;
import com.forgetops.common.ClusterLock;
import com.forgetops.common.SharedRun;
import com.forgetops.lineage.LineageModel.Passport;
import com.forgetops.lineage.LineageModel.PassportStatus;
import com.forgetops.lineage.LineageService;
import com.forgetops.surgeon.Redaction;
import com.forgetops.vector.VectorStore.Hit;
import com.forgetops.vector.VectorStore.PurgeReport;
import com.forgetops.vector.VectorStore.Replacement;
import com.forgetops.vector.VectorStore;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Erases one person from a vector store. Two modes, on purpose:
 *
 *  SOFT_DELETE  what most teams do: call the delete API. Search stops returning the points,
 *               but the bytes stay on disk (ghost data). Passports stay LIVE, because the
 *               copy still physically exists; ForgetOps does not pretend otherwise.
 *
 *  PURGE        what ForgetOps does: rebuild the collection without the person, swap the alias,
 *               drop the old files, delete and replace the snapshots. Passports become ERASED.
 *
 * Day 9, surgical repair: inside a purge, a chunk she SHARES with someone else (Rahul's message that
 * describes her) is not thrown away. Her details are cut out, the cleaned text is embedded again, and
 * the point is written into the NEW physical collection with the same id. The old version dies with
 * the old collection's files. Rahul keeps a searchable chunk; Priya is not in it, not even on disk.
 * A shared chunk where none of her details can be found is removed instead: when in doubt, take it out.
 *
 * Day 19, many people at once: a rebuild costs the same for one person as for fifty, so everyone who is waiting
 * shares the next one (SharedRun), one rebuild at a time across all instances (ClusterLock). And a point that is
 * missing from the index proves nothing: as long as her passport is LIVE, the collection is rebuilt.
 */
@Service
public class VectorErasureService {

    private static final Logger log = LoggerFactory.getLogger(VectorErasureService.class);

    /** ForgetOps store name -> the logical vector collection it lives in. */
    static final Map<String, String> VECTOR_STORES = Map.of("qdrant.support_chunks", "support_chunks");
    static final String VECTOR_BACKUPS = "backups.qdrant";
    /**
     * On a repaired point: whose passports were cut out of it, so a retried step knows that HER repair already
     * happened. (Until Day 19 this was a plain "true", and the second person in a chunk was taken for repaired.)
     */
    static final String REPAIRED = "forgetops_repaired";
    /** At most this many people share one rebuild. */
    static final int MOST_PER_REBUILD = 200;

    public enum Mode { SOFT_DELETE, PURGE }

    /**
     * @param pointsTargeted          points holding her (removed + repaired)
     * @param pointsRepaired          shared points kept with her details cut out and a fresh vector
     * @param pointsStillVisibleInApi removed points the API still returns (must be 0 after a purge)
     */
    public record VectorErasureResult(UUID subjectId, String store, Mode mode, int pointsTargeted,
                                      int pointsRepaired, int pointsStillVisibleInApi, int passportsErased,
                                      PurgeReport purge, String warning) {
    }

    private final VectorStore vectors;
    private final LineageService lineage;
    private final EmbeddingModel embedder;
    /** Day 13 chaos test: the first purge blanks her chunks but leaves their vectors. */
    private final AtomicBoolean leaveGhostVectors;
    private final Map<String, SharedRun<Order, VectorErasureResult>> rebuilds = new ConcurrentHashMap<>();
    private final ClusterLock lock;

    /** One person's place in the next rebuild. */
    private record Order(UUID subjectId, List<String> needles) {
    }

    public VectorErasureService(VectorStore vectors, LineageService lineage, EmbeddingModel embedder) {
        this(vectors, lineage, embedder, false);
    }

    public VectorErasureService(VectorStore vectors, LineageService lineage, EmbeddingModel embedder,
                                boolean ghostVector) {
        this(vectors, lineage, embedder, ClusterLock.NONE, ghostVector);
    }

    @Autowired
    public VectorErasureService(VectorStore vectors, LineageService lineage, EmbeddingModel embedder, ClusterLock lock,
                                @Value("${forgetops.chaos.ghost-vector:false}") boolean ghostVector) {
        this.leaveGhostVectors = new AtomicBoolean(ghostVector);
        if (ghostVector) {
            log.warn("CHAOS TEST ARMED: the first vector purge will blank her chunks' text and keep their vectors");
        }
        this.lock = lock;
        this.vectors = vectors;
        this.lineage = lineage;
        this.embedder = embedder;
    }

    /** Without needles: every chunk she is in is removed, shared or not (Day 4 behaviour). */
    public VectorErasureResult erase(UUID subjectId, String store, Mode mode) {
        return erase(subjectId, store, mode, List.of());
    }

    /** With needles (her details + the Tracer's confirmed phrases), shared chunks are repaired. */
    public VectorErasureResult erase(UUID subjectId, String store, Mode mode, List<String> needles) {
        String collection = VECTOR_STORES.get(store);
        if (collection == null) {
            throw new IllegalArgumentException("Store '" + store + "' is not a vector store ForgetOps can purge");
        }
        if (mode == Mode.SOFT_DELETE) {
            return softDelete(subjectId, store, collection);
        }
        if (lineage.liveCopies(subjectId, store).isEmpty()) {
            return nothing(subjectId, store);
        }
        return rebuilds.computeIfAbsent(store, st -> new SharedRun<>(MOST_PER_REBUILD,
                orders -> lock.alone("rebuild:" + collection, () -> purge(st, collection, orders))))
                .submit(new Order(subjectId, List.copyOf(needles)));
    }

    private static VectorErasureResult nothing(UUID subjectId, String store) {
        return new VectorErasureResult(subjectId, store, Mode.PURGE, 0, 0, 0, 0, null,
                "Nothing to erase: no LIVE copies in " + store);
    }

    private VectorErasureResult softDelete(UUID subjectId, String store, String collection) {
        Set<UUID> pointIds = byPoint(lineage.liveCopies(subjectId, store)).keySet();
        vectors.delete(collection, pointIds);
        int visible = vectors.retrieve(collection, pointIds).size();
        return new VectorErasureResult(subjectId, store, Mode.SOFT_DELETE, pointIds.size(), 0, visible, 0, null,
                pointIds.isEmpty() ? "Nothing to erase: no LIVE copies in " + store
                        : "Deleted through the API only. The data may still be on disk and in snapshots (ghost data), "
                        + "so the passports stay LIVE.");
    }

    private static Map<UUID, List<Passport>> byPoint(List<Passport> copies) {
        Map<UUID, List<Passport>> out = new LinkedHashMap<>();
        copies.forEach(p -> out.computeIfAbsent(pointId(p.locator()), k -> new ArrayList<>()).add(p));
        return out;
    }

    /** What the next version will look like. Orders are applied one after another, so each sees the ones before. */
    private static final class NextVersion {
        private final Map<UUID, Hit> before = new HashMap<>();
        private final Set<UUID> remove = new LinkedHashSet<>();
        private final Map<UUID, Map<String, Object>> repaired = new LinkedHashMap<>();     // point -> its new payload
        private final Map<UUID, Set<UUID>> left = new HashMap<>();                         // point -> people already cut out
        private boolean mustRebuild;
    }

    /** One rebuild for all of these people. Same decisions, point by point, as if they had come one by one. */
    private List<VectorErasureResult> purge(String store, String collection, List<Order> orders) {
        vectors.dropLeftovers(collection);
        NextVersion next = new NextVersion();
        List<Map<UUID, List<Passport>>> hers = new ArrayList<>();
        Set<UUID> all = new LinkedHashSet<>();
        for (Order o : orders) {
            Map<UUID, List<Passport>> points = byPoint(lineage.liveCopies(o.subjectId(), store));
            hers.add(points);
            all.addAll(points.keySet());
        }
        vectors.retrieve(collection, all).forEach(h -> next.before.put(h.id(), h));
        for (int i = 0; i < orders.size(); i++) {
            Order o = orders.get(i);
            hers.get(i).forEach((point, passports) -> plan(next, store, o, point, passports));
        }

        Map<UUID, Replacement> repair = new LinkedHashMap<>();
        next.repaired.forEach((id, payload) ->
                repair.put(id, new Replacement(embedder.embed(String.valueOf(payload.get("text"))), payload)));
        PurgeReport report = null;
        if (!next.remove.isEmpty() && leaveGhostVectors.compareAndSet(true, false)) {
            report = purgeButKeepVectors(collection, List.copyOf(next.remove), repair, next.before);
        } else if (next.mustRebuild || !next.remove.isEmpty() || !repair.isEmpty()) {
            report = vectors.purge(collection, next.remove, repair);
        }

        // Read back: a repaired point must not contain any detail of anyone who was in it.
        Map<UUID, String> texts = new HashMap<>();
        vectors.retrieve(collection, repair.keySet()).forEach(h -> texts.put(h.id(), String.valueOf(h.payload().get("text"))));
        for (int i = 0; i < orders.size(); i++) {
            List<String> needles = orders.get(i).needles();
            if (hers.get(i).keySet().stream().filter(texts::containsKey)
                    .anyMatch(id -> Redaction.containsAny(texts.get(id), needles))) {
                throw new IllegalStateException("Someone's details are still inside a repaired vector chunk");
            }
        }

        List<VectorErasureResult> results = new ArrayList<>();
        int backups = backupPassports(collection, orders, report);
        for (int i = 0; i < orders.size(); i++) {
            results.add(settle(store, collection, orders.get(i), hers.get(i), next, report, i == 0 ? backups : 0));
        }
        return results;
    }

    /** Decide about one point of hers: remove it, repair it, or notice an earlier attempt already did the work. */
    private void plan(NextVersion next, String store, Order order, UUID point, List<Passport> passports) {
        Hit hit = next.before.get(point);
        if (hit == null) {
            // Not in the index, but her passport is LIVE: deleted by the normal API, or by an attempt that died.
            // Its bytes may still be in the files, so only a rebuild settles it.
            next.mustRebuild = true;
            return;
        }
        if (next.remove.contains(point)) {
            return;                                    // someone in this rebuild already takes the whole chunk out
        }
        Set<UUID> left = next.left.computeIfAbsent(point, p -> new HashSet<>());
        Map<String, Object> payload = next.repaired.getOrDefault(point, hit.payload());
        Set<UUID> herPassports = new LinkedHashSet<>();
        passports.forEach(p -> herPassports.add(p.id()));
        String text = String.valueOf(payload.getOrDefault("text", ""));
        String cleaned = order.needles().isEmpty() ? text : Redaction.redact(text, order.needles());
        boolean shared = !order.needles().isEmpty() && sharedWithOthers(order.subjectId(), left, store, point);
        if (shared && !cleaned.equals(text)) {
            next.repaired.put(point, cleanedPayload(payload, cleaned, herPassports));
            left.add(order.subjectId());
        } else if (!shared || !repairedFor(hit.payload(), herPassports)) {
            next.remove.add(point);                    // hers alone, or she is in it but we can't find where
            next.repaired.remove(point);
        }
    }

    /** Passports follow the physical truth. */
    private VectorErasureResult settle(String store, String collection, Order order, Map<UUID, List<Passport>> hers,
                                       NextVersion next, PurgeReport report, int backups) {
        List<UUID> stays = hers.keySet().stream().filter(id -> next.before.containsKey(id) && !next.remove.contains(id)).toList();
        List<UUID> gone = hers.keySet().stream().filter(id -> !stays.contains(id)).toList();
        int erased = backups + lineage.markErased(stays.stream()
                .flatMap(id -> hers.get(id).stream()).map(Passport::id).toList());         // Rahul's chunk is still Rahul's
        erased += lineage.markErasedCopies(store, gone.stream().map(id -> "point:" + id).toList());   // gone for everyone in it
        int visible = vectors.retrieve(collection, gone).size();
        int repaired = (int) stays.stream().filter(next.repaired::containsKey).count();
        return new VectorErasureResult(order.subjectId(), store, Mode.PURGE, hers.size(), repaired, visible, erased, report, null);
    }

    private int backupPassports(String collection, List<Order> orders, PurgeReport report) {
        // Snapshots that are gone (deleted now, or by an attempt that died) held everyone, so they are ERASED for everyone...
        Set<String> gone = new LinkedHashSet<>();
        if (report != null) {
            report.snapshotsDeleted().forEach(s -> gone.add("snapshot:" + s));
        }
        Set<String> there = new HashSet<>();
        vectors.listSnapshots(collection).forEach(s -> there.add("snapshot:" + s));
        orders.forEach(o -> lineage.liveCopies(o.subjectId(), VECTOR_BACKUPS).stream().map(Passport::locator)
                .filter(l -> !there.contains(l)).forEach(gone::add));
        int erased = gone.isEmpty() ? 0 : lineage.markErasedCopies(VECTOR_BACKUPS, List.copyOf(gone));
        // ...and the clean replacement snapshot is a new copy of everyone who is left.
        if (report != null && report.replacementSnapshot() != null) {
            Set<UUID> remaining = remainingChunkPassports(collection);
            if (!remaining.isEmpty()) {
                lineage.derive(VECTOR_BACKUPS, "snapshot:" + report.replacementSnapshot(), "backup", List.copyOf(remaining));
            }
        }
        return erased;
    }

    private static boolean repairedFor(Map<String, Object> payload, Set<UUID> herPassports) {
        return payload.get(REPAIRED) instanceof List<?> done
                && done.stream().map(Object::toString).toList().containsAll(herPassports.stream().map(UUID::toString).toList());
    }

    /**
     * CHAOS TEST ONLY (Day 13): a purge as a careless team would write it. Text, customer id and passports are
     * blanked, so every text search finds nothing; the vector computed from her message stays. Once.
     */
    private PurgeReport purgeButKeepVectors(String collection, List<UUID> remove, Map<UUID, Replacement> repair,
                                            Map<UUID, Hit> existing) {
        log.error("CHAOS: blanking {} chunk(s) of hers but keeping their vectors", remove.size());
        Map<UUID, Replacement> all = new LinkedHashMap<>(repair);
        for (UUID id : remove) {
            String text = String.valueOf(existing.get(id).payload().getOrDefault("text", ""));
            all.put(id, new Replacement(embedder.embed(text), Map.of()));
        }
        return vectors.purge(collection, List.of(), all);
    }

    /** Someone else (still LIVE, and not already cut out by this rebuild) is in this chunk too. */
    private boolean sharedWithOthers(UUID subjectId, Set<UUID> left, String store, UUID pointId) {
        return lineage.occupants(store, "point:" + pointId).subjects().stream()
                .anyMatch(o -> o.status() == PassportStatus.LIVE && !o.subjectId().equals(subjectId) && !left.contains(o.subjectId()));
    }

    /** Same payload, cleaned text, her passports out of the list (future copies made from it won't carry her). */
    static Map<String, Object> cleanedPayload(Map<String, Object> payload, String cleaned, Set<UUID> herPassportIds) {
        Map<String, Object> out = new LinkedHashMap<>(payload);
        out.put("text", cleaned);
        if (payload.get("passport_ids") instanceof List<?> ids) {
            out.put("passport_ids", ids.stream().map(Object::toString)
                    .filter(id -> !herPassportIds.contains(UUID.fromString(id))).toList());
        }
        List<String> done = new ArrayList<>();
        if (payload.get(REPAIRED) instanceof List<?> earlier) {
            earlier.forEach(id -> done.add(id.toString()));
        }
        herPassportIds.forEach(id -> done.add(id.toString()));
        out.put(REPAIRED, List.copyOf(done));
        return out;
    }

    private Set<UUID> remainingChunkPassports(String collection) {
        Set<UUID> ids = new LinkedHashSet<>();
        for (Hit h : vectors.scroll(collection, 10_000)) {
            if (h.payload().get("passport_ids") instanceof List<?> list) {
                list.forEach(id -> ids.add(UUID.fromString(id.toString())));
            }
        }
        return ids;
    }

    /** "point:6f1c..." -> the Qdrant point id. */
    static UUID pointId(String locator) {
        if (!locator.startsWith("point:")) {
            throw new IllegalStateException("Unexpected vector locator: " + locator);
        }
        return UUID.fromString(locator.substring("point:".length()));
    }
}
