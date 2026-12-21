package com.forgetops.company;

import com.forgetops.vector.VectorStore;
import com.forgetops.vector.VectorStore.Hit;
import org.springframework.stereotype.Service;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static com.forgetops.company.CompanyModel.COLLECTION;

/**
 * The company's "nightly backup" of its vector database: a Qdrant snapshot.
 * A snapshot is a full copy of the collection, so it gets a passport for every customer inside it.
 */
@Service
public class CompanyBackupService {

    public static final String STORE_VECTOR_BACKUPS = "backups.qdrant";

    private final VectorStore vectors;
    private final ForgetOpsClient forgetOps;

    public CompanyBackupService(VectorStore vectors, ForgetOpsClient forgetOps) {
        this.vectors = vectors;
        this.forgetOps = forgetOps;
    }

    public record BackupResult(String snapshot, int pointsInside, int customersInside) {
    }

    public BackupResult backupVectors() {
        List<Hit> points = vectors.scroll(COLLECTION, 10_000);
        Set<UUID> sources = new LinkedHashSet<>();
        for (Hit h : points) {
            if (h.payload().get("passport_ids") instanceof List<?> ids) {
                ids.forEach(id -> sources.add(UUID.fromString(id.toString())));
            }
        }
        String snapshot = vectors.snapshot(COLLECTION);
        List<UUID> passports = sources.isEmpty() ? List.of()
                : forgetOps.derive(STORE_VECTOR_BACKUPS, "snapshot:" + snapshot, "backup", sources);
        return new BackupResult(snapshot, points.size(), passports.size());
    }
}
