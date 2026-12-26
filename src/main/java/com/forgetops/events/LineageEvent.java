package com.forgetops.events;

import tools.jackson.databind.json.JsonMapper;

import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;

/**
 * Day 17: "we just made (or deleted) a copy of someone's data". What a company system tells ForgetOps through
 * Kafka. Ids only, on purpose: a Kafka topic is an append-only log in which nobody can delete one person's
 * messages, so nothing personal may ever go in.
 *
 * eventId is made by the sender, once. It's what lets the receiver recognise a second delivery.
 */
public record LineageEvent(UUID eventId, Type type, UUID subjectId, String store, String locator, String purpose) {

    public enum Type { COPY_CREATED, COPY_DELETED }

    static final int MAX_LENGTH = 2_000;
    private static final JsonMapper JSON = JsonMapper.builder().build();

    /** Thrown for a message that will never become valid, however often it is delivered. */
    public static class Malformed extends RuntimeException {
        private final transient UUID subjectId;

        Malformed(String why, UUID subjectId) {
            super(why);
            this.subjectId = subjectId;
        }

        /** Who it was about, if that much could be read. */
        public UUID subjectId() {
            return subjectId;
        }
    }

    public String toJson() {
        Map<String, Object> m = new TreeMap<>();
        m.put("eventId", eventId.toString());
        m.put("type", type.name());
        m.put("subjectId", subjectId.toString());
        m.put("store", store);
        m.put("locator", locator);
        m.put("purpose", purpose);
        m.put("v", 1);
        return JSON.writeValueAsString(m);
    }

    public static LineageEvent parse(String json) {
        UUID subject = null;
        try {
            if (json == null || json.length() > MAX_LENGTH) {
                throw new Malformed("Empty, or longer than " + MAX_LENGTH + " characters", null);
            }
            Map<?, ?> m = JSON.readValue(json, Map.class);
            subject = uuid(m, "subjectId", null);
            if (!Integer.valueOf(1).equals(m.get("v"))) {
                throw new Malformed("Unknown event version", subject);
            }
            Type type;
            try {
                type = Type.valueOf(String.valueOf(m.get("type")));
            } catch (IllegalArgumentException e) {
                throw new Malformed("Unknown event type", subject);
            }
            return new LineageEvent(uuid(m, "eventId", subject), type, subject, text(m, "store", 100, subject),
                    text(m, "locator", 500, subject), text(m, "purpose", 100, subject));
        } catch (Malformed e) {
            throw e;
        } catch (RuntimeException e) {
            throw new Malformed("Not a JSON object", subject);          // never repeat the message itself
        }
    }

    private static UUID uuid(Map<?, ?> m, String field, UUID subject) {
        try {
            return UUID.fromString((String) m.get(field));
        } catch (RuntimeException e) {
            throw new Malformed(field + " is missing or not a UUID", subject);
        }
    }

    private static String text(Map<?, ?> m, String field, int max, UUID subject) {
        if (m.get(field) instanceof String s && !s.isBlank() && s.length() <= max) {
            return s;
        }
        throw new Malformed(field + " is missing or too long", subject);
    }
}
