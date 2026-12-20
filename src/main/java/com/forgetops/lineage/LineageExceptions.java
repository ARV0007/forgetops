package com.forgetops.lineage;

import java.util.Collection;
import java.util.UUID;

public final class LineageExceptions {

    private LineageExceptions() {
    }

    public static class UnknownStore extends RuntimeException {
        public UnknownStore(String store) {
            super("Unknown data store '" + store + "'. Register it in data_store first (GET /api/v1/stores lists them)");
        }
    }

    public static class PassportNotFound extends RuntimeException {
        public PassportNotFound(Collection<UUID> ids) {
            super("No passport with id(s) " + ids);
        }
    }

    public static class SourceNotLive extends RuntimeException {
        public SourceNotLive(UUID id) {
            super("Passport " + id + " is no longer LIVE; nothing new may be derived from forgotten data");
        }
    }

    public static class CopyAlreadyRegistered extends RuntimeException {
        public CopyAlreadyRegistered(UUID subjectId, String store, String locator) {
            super("Subject " + subjectId + " already has a passport for " + store + " / " + locator);
        }
    }
}
