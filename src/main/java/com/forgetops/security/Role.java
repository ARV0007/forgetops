package com.forgetops.security;

/**
 * Who may do what. Roles are assigned in configuration (the server), never by a request.
 *
 *   OPERATOR  privacy operations: start erasures, read plans, lineage and decrypted records, run the agents
 *   APPROVER  the DPO: approve, reject or retry an erasure (never one they requested: four-eyes)
 *   LEGAL     place and release legal holds
 *   COMPANY   the protected company's service account: its own API, registering people, records, passports
 *   ADMIN     break-glass tools that bypass the saga (direct key shred, direct vector erase, forensics)
 *   AGENT     Day 11: an AI agent: the MCP endpoint only, whose tools are all read-only
 */
public enum Role {
    OPERATOR, APPROVER, LEGAL, COMPANY, ADMIN, AGENT;

    /** The authority name Spring Security checks with hasRole(...). */
    public String authority() {
        return "ROLE_" + name();
    }
}
