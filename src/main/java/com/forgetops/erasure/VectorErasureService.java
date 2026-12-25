package com.forgetops.erasure;

import com.forgetops.ai.EmbeddingModel;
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
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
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
 */
@Service
public class VectorErasureService {

    private static final Logger log = LoggerFactory.getLogger(VectorErasureService.class);

    /** ForgetOps store name -> the logical vector collection it lives in. */
    static final Map<String, String> VECTOR_STORES = Map.of("qdrant.support_chunks", "support_chunks");
    static final String VECTOR_BACKUPS = "backups.qdrant";
    /** Payload flag on a repaired point, so a retried step knows the repair already happened. */
    static final String REPAIRED = "forgetops_repaired";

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

    public VectorErasureService(VectorStore vectors, LineageService lineage, EmbeddingModel embedder) {
        this(vectors, lineage, embedder, false);
    }

    @Autowired
    public VectorErasureService(VectorStore vectors, LineageService lineage, EmbeddingModel embedder,
                                @Value("${forgetops.chaos.ghost-vector:false}") boolean ghostVector) {
        this.leaveGhostVectors = new AtomicBoolean(ghostVector);
        if (ghostVector) {
            log.warn("CHAOS TEST ARMED: the first vector purge will blank her chunks' text and keep their vectors");
        }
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
        List<Passport> copies = lineage.liveCopies(subjectId, store);
        Map<UUID, List<Passport>> herByPoint = new LinkedHashMap<>();
        copies.forEach(p -> herByPoint.computeIfAbsent(pointId(p.locator()), k -> new ArrayList<>()).add(p));
        List<UUID> pointIds = List.copyOf(herByPoint.keySet());
        if (pointIds.isEmpty()) {
            return new VectorErasureResult(subjectId, store, mode, 0, 0, 0, 0, null,
                    "Nothing to erase: no LIVE copies in " + store);
        }

        if (mode == Mode.SOFT_DELETE) {
            vectors.delete(collection, pointIds);
            int visible = vectors.retrieve(collection, pointIds).size();
            return new VectorErasureResult(subjectId, store, mode, pointIds.size(), 0, visible, 0, null,
                    "Deleted through the API only. The data may still be on disk and in snapshots (ghost data), "
                            + "so the passports stay LIVE.");
        }

        // Decide, point by point: remove it, repair it, or notice an earlier attempt already did the work.
        Set<UUID> herPassportIds = new LinkedHashSet<>();
        copies.forEach(p -> herPassportIds.add(p.id()));
        Map<UUID, Hit> existing = new HashMap<>();
        vectors.retrieve(collection, pointIds).forEach(h -> existing.put(h.id(), h));
        List<UUID> remove = new ArrayList<>();
        Map<UUID, Replacement> repair = new LinkedHashMap<>();
        List<UUID> alreadyGone = new ArrayList<>();
        List<UUID> alreadyRepaired = new ArrayList<>();
        for (UUID id : pointIds) {
            Hit hit = existing.get(id);
            if (hit == null) {
                alreadyGone.add(id);                       // an earlier attempt removed it
                continue;
            }
            if (!sharedWithOthers(subjectId, store, id) || needles.isEmpty()) {
                remove.add(id);
                continue;
            }
            String text = String.valueOf(hit.payload().getOrDefault("text", ""));
            String cleaned = Redaction.redact(text, needles);
            if (!cleaned.equals(text)) {
                repair.put(id, new Replacement(embedder.embed(cleaned), cleanedPayload(hit.payload(), cleaned, herPassportIds)));
            } else if (Boolean.TRUE.equals(hit.payload().get(REPAIRED))) {
                alreadyRepaired.add(id);                   // repaired by an earlier attempt that died before the passports changed
            } else {
                remove.add(id);                            // she is in it, but we can't find where: take it out
            }
        }

        PurgeReport report;
        if (!remove.isEmpty() && leaveGhostVectors.compareAndSet(true, false)) {
            report = purgeButKeepVectors(collection, remove, repair, existing);
        } else {
            report = remove.isEmpty() && repair.isEmpty() ? null : vectors.purge(collection, remove, repair);
        }

        // Read back: the repaired points must not contain any of her details.
        if (!repair.isEmpty()) {
            boolean leftover = vectors.retrieve(collection, repair.keySet()).stream()
                    .anyMatch(h -> Redaction.containsAny(String.valueOf(h.payload().get("text")), needles));
            if (leftover) {
                throw new IllegalStateException("Her details are still inside a repaired vector chunk");
            }
        }

        // Passports follow the physical truth.
        int erased = 0;
        List<UUID> repaired = new ArrayList<>(repair.keySet());
        repaired.addAll(alreadyRepaired);
        erased += lineage.markErased(repaired.stream()
                .flatMap(id -> herByPoint.get(id).stream()).map(Passport::id).toList());   // Rahul's chunk is still Rahul's
        List<UUID> gone = new ArrayList<>(remove);
        gone.addAll(alreadyGone);
        erased += lineage.markErasedCopies(store, gone.stream().map(id -> "point:" + id).toList()); // gone for everyone in it
        if (report != null) {
            // The deleted snapshots held everyone in the collection, so their passports are ERASED for everyone...
            erased += lineage.markErasedCopies(VECTOR_BACKUPS,
                    report.snapshotsDeleted().stream().map(s -> "snapshot:" + s).toList());
            // ...and the clean replacement snapshot is a new copy of everyone who is left.
            if (report.replacementSnapshot() != null) {
                Set<UUID> remaining = remainingChunkPassports(collection);
                if (!remaining.isEmpty()) {
                    lineage.derive(VECTOR_BACKUPS, "snapshot:" + report.replacementSnapshot(), "backup", List.copyOf(remaining));
                }
            }
        }
        int visible = vectors.retrieve(collection, remove).size();
        return new VectorErasureResult(subjectId, store, mode, pointIds.size(), repair.size(), visible, erased,
                report, null);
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

    /** Someone else (still LIVE) is in this chunk too. */
    private boolean sharedWithOthers(UUID subjectId, String store, UUID pointId) {
        return lineage.occupants(store, "point:" + pointId).subjects().stream()
                .anyMatch(o -> o.status() == PassportStatus.LIVE && !o.subjectId().equals(subjectId));
    }

    /** Same payload, cleaned text, her passports out of the list (future copies made from it won't carry her). */
    static Map<String, Object> cleanedPayload(Map<String, Object> payload, String cleaned, Set<UUID> herPassportIds) {
        Map<String, Object> out = new LinkedHashMap<>(payload);
        out.put("text", cleaned);
        if (payload.get("passport_ids") instanceof List<?> ids) {
            out.put("passport_ids", ids.stream().map(Object::toString)
                    .filter(id -> !herPassportIds.contains(UUID.fromString(id))).toList());
        }
        out.put(REPAIRED, true);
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
