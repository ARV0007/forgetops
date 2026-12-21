package com.forgetops.erasure;

import com.forgetops.lineage.LineageModel.Passport;
import com.forgetops.lineage.LineageService;
import com.forgetops.vector.VectorStore;
import com.forgetops.vector.VectorStore.Hit;
import com.forgetops.vector.VectorStore.PurgeReport;
import org.springframework.stereotype.Service;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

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
 * This is the first "Surgeon" step; on Day 5 it becomes one activity inside a Temporal saga.
 */
@Service
public class VectorErasureService {

    /** ForgetOps store name -> the logical vector collection it lives in. */
    static final Map<String, String> VECTOR_STORES = Map.of("qdrant.support_chunks", "support_chunks");
    static final String VECTOR_BACKUPS = "backups.qdrant";

    public enum Mode { SOFT_DELETE, PURGE }

    public record VectorErasureResult(UUID subjectId, String store, Mode mode, int pointsTargeted,
                                      int pointsStillVisibleInApi, int passportsErased,
                                      PurgeReport purge, String warning) {
    }

    private final VectorStore vectors;
    private final LineageService lineage;

    public VectorErasureService(VectorStore vectors, LineageService lineage) {
        this.vectors = vectors;
        this.lineage = lineage;
    }

    public VectorErasureResult erase(UUID subjectId, String store, Mode mode) {
        String collection = VECTOR_STORES.get(store);
        if (collection == null) {
            throw new IllegalArgumentException("Store '" + store + "' is not a vector store ForgetOps can purge");
        }
        List<Passport> copies = lineage.liveCopies(subjectId, store);
        List<UUID> pointIds = copies.stream().map(p -> pointId(p.locator())).toList();
        if (pointIds.isEmpty()) {
            return new VectorErasureResult(subjectId, store, mode, 0, 0, 0, null,
                    "Nothing to erase: no LIVE copies in " + store);
        }

        if (mode == Mode.SOFT_DELETE) {
            vectors.delete(collection, pointIds);
            int visible = vectors.retrieve(collection, pointIds).size();
            return new VectorErasureResult(subjectId, store, mode, pointIds.size(), visible, 0, null,
                    "Deleted through the API only. The data may still be on disk and in snapshots (ghost data), "
                            + "so the passports stay LIVE.");
        }

        PurgeReport report = vectors.purge(collection, pointIds);
        int erased = lineage.markErased(copies.stream().map(Passport::id).toList());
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
        int visible = vectors.retrieve(collection, pointIds).size();
        return new VectorErasureResult(subjectId, store, mode, pointIds.size(), visible, erased, report, null);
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
