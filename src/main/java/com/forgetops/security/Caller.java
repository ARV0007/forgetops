package com.forgetops.security;

import java.security.Principal;
import java.util.Locale;
import java.util.Set;

/**
 * An authenticated caller: a name and its roles, both from server-side configuration.
 *
 * Requests used to say who they came from ("requestedBy", "by", "placedBy"). That was spoofable: anyone
 * could approve as "dpo-meera". Now the name always comes from the API key. A request may still carry
 * the old field, but only if it names the caller itself; anything else is refused (403).
 */
public record Caller(String name, Set<Role> roles) {

    /** Thrown when a request claims to come from someone other than the caller. */
    public static class Impersonation extends RuntimeException {
        public Impersonation(String field) {
            super("'" + field + "' must be the authenticated caller (or left out)");
        }
    }

    /** The caller's name; a non-blank claimed name must match it. */
    public static String resolve(Principal principal, String claimed, String field) {
        if (principal == null || principal.getName() == null) {
            throw new IllegalStateException("No authenticated caller");
        }
        String name = principal.getName();
        if (claimed != null && !claimed.isBlank()
                && !claimed.trim().toLowerCase(Locale.ROOT).equals(name.toLowerCase(Locale.ROOT))) {
            throw new Impersonation(field);
        }
        return name;
    }
}
