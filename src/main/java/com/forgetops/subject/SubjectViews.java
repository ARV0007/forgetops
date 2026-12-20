package com.forgetops.subject;

import jakarta.validation.constraints.NotBlank;

import java.time.Instant;
import java.util.UUID;

/** Request and response shapes for the subject API, kept together because they are tiny. */
public final class SubjectViews {

    private SubjectViews() {
    }

    public record CreateSubjectRequest(@NotBlank String externalRef) {
    }

    public record AddRecordRequest(@NotBlank String field, @NotBlank String value, @NotBlank String purpose) {
    }

    public record RecordCreated(UUID recordId, UUID subjectId) {
    }

    /** What the app can read. After shredding: readable=false, value=null. */
    public record RecordView(UUID id, String field, String purpose, boolean readable, String value, String note) {
    }

    /** What a backup or a DBA would see: the bytes are still there, but they are just noise. */
    public record RawRecordView(UUID id, String field, int ciphertextBytes, String ciphertextPreview,
                                String wrappedKeyPreview) {
    }

    /**
     * Proof returned by the shred endpoint.
     * copiesNeutralized: copies the key destruction made unreadable (records, backups).
     * copiesStillLive:   copies a key cannot reach (vectors, memory, caches, logs); the rest of ForgetOps exists for these.
     */
    public record ShredResult(UUID subjectId, String keyName, String keyVault, Instant shreddedAt,
                              boolean keyStillExists, int recordsNowUnreadable,
                              int copiesNeutralized, int copiesStillLive) {
    }
}
