package com.forgetops.saga;

import com.forgetops.company.CompanyBackupService;
import com.forgetops.company.CompanyModel;
import com.forgetops.erasure.VectorErasureService.Mode;
import com.forgetops.erasure.VectorErasureService.VectorErasureResult;
import com.forgetops.erasure.VectorErasureService;
import com.forgetops.saga.ErasureModel.EraseOutcome;
import com.forgetops.surgeon.NeedleFinder;
import com.forgetops.vector.VectorStore.PurgeReport;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.UUID;

/**
 * Day 4's purge (rebuild + alias swap + snapshot replacement), wrapped as a saga step.
 * Day 9: chunks she shares with others are repaired inside the same rebuild (her details cut out,
 * embedded again) instead of being thrown away. The needles include the Tracer's confirmed phrases.
 */
@Component
public class VectorPurgeEraser implements StoreEraser {

    public static final String STEP = "PURGE_VECTORS";

    private final VectorErasureService vectors;
    private final NeedleFinder needles;

    public VectorPurgeEraser(VectorErasureService vectors, NeedleFinder needles) {
        this.vectors = vectors;
        this.needles = needles;
    }

    @Override
    public String step() {
        return STEP;
    }

    @Override
    public List<String> stores() {
        return List.of(CompanyModel.STORE_CHUNKS, CompanyBackupService.STORE_VECTOR_BACKUPS);
    }

    @Override
    public int order() {
        return 20;
    }

    @Override
    public String what() {
        return "Rebuild the vector collection without this person (chunks shared with others are repaired"
                + " and embedded again), swap the alias, replace the snapshots";
    }

    /**
     * Idempotent because it works from the passports: a finished purge marked them ERASED,
     * so a second run finds no LIVE copies and does nothing.
     */
    @Override
    public EraseOutcome erase(UUID subjectId) {
        VectorErasureResult result = vectors.erase(subjectId, CompanyModel.STORE_CHUNKS, Mode.PURGE,
                needles.needlesFor(subjectId));
        if (result.pointsTargeted() == 0) {
            return new EraseOutcome(0, true, "Nothing left to purge: an earlier attempt already did it");
        }
        PurgeReport purge = result.purge();
        if (purge == null) {
            return new EraseOutcome(result.passportsErased(), true,
                    "An earlier attempt already rebuilt the collection; passports brought up to date");
        }
        return new EraseOutcome(result.passportsErased(), false,
                "Rebuilt %s -> %s (one rebuild for everyone waiting): removed %d chunk(s), repaired %d shared chunk(s) (details cut out, embedded again), kept %d other(s), replaced %d snapshot(s)"
                        .formatted(purge.oldPhysical(), purge.newPhysical(), purge.softDeleted() - purge.pointsRepaired(),
                                purge.pointsRepaired(), purge.pointsCopied(), purge.snapshotsDeleted().size()));
    }
}
