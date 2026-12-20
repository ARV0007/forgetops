package com.forgetops.subject;

import java.time.Instant;
import java.util.UUID;

/** Exactly what sits in the personal_record table: no plaintext anywhere. */
public record PersonalRecordRow(
        UUID id,
        UUID subjectId,
        String field,
        String purpose,
        String wrappedDek,
        byte[] ciphertext,
        Instant createdAt) {
}
