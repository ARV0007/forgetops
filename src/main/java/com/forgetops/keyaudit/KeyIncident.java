package com.forgetops.keyaudit;

import java.time.Instant;
import java.util.UUID;

public record KeyIncident(UUID id, Kind kind, UUID subjectId, Instant foundAt, Instant resolvedAt, String note) {

    public enum Kind {
        /** Her key was destroyed, and it is back. */
        RESURRECTED,
        /** She never asked to be forgotten, and her key is gone: her data can't be read any more. */
        LOST
    }
}
