package com.forgetops.subject;

import java.time.Instant;
import java.util.UUID;

/** One real person whose data we hold. */
public record Subject(
        UUID id,
        String externalRef,
        String keyName,
        SubjectStatus status,
        Instant createdAt,
        Instant shreddedAt) {

    public boolean hasBeenShredded() {
        return status == SubjectStatus.SHREDDED;
    }
}
