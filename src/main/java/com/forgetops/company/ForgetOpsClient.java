package com.forgetops.company;

import java.util.Collection;
import java.util.List;
import java.util.UUID;

/**
 * The ONLY way the demo company talks to ForgetOps. In a real deployment this would be a
 * small SDK calling the ForgetOps HTTP API; here it is called in-process.
 * Keeping this boundary narrow means the company code never touches ForgetOps internals.
 */
public interface ForgetOpsClient {

    /** The ForgetOps subject for this customer, registering them on first contact. */
    UUID ensureSubject(String customerRef);

    /** "This customer just gave us data, stored here." Returns the passport id. */
    UUID registerOriginal(UUID subjectId, String store, String locator, String purpose);

    /** "We made something new from these copies." Returns one passport id per person inside it. */
    List<UUID> derive(String store, String locator, String purpose, Collection<UUID> sourcePassportIds);
}
