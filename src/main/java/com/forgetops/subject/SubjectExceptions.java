package com.forgetops.subject;

import java.util.UUID;

/** Domain errors for subjects. The web layer turns each into the right HTTP status. */
public final class SubjectExceptions {

    private SubjectExceptions() {
    }

    public static class NotFound extends RuntimeException {
        public NotFound(UUID id) {
            super("No data subject with id " + id);
        }
    }

    public static class AlreadyExists extends RuntimeException {
        public AlreadyExists(String externalRef) {
            super("A data subject with externalRef '" + externalRef + "' already exists");
        }
    }

    public static class AlreadyShredded extends RuntimeException {
        public AlreadyShredded(UUID id) {
            super("Data subject " + id + " has been shredded; no new data can be stored for them");
        }
    }
}
