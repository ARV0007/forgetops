package com.forgetops.keyvault;

import java.util.Arrays;

/**
 * A data key in two forms.
 *
 * @param plaintext the raw 256-bit key; use it once, then call {@link #wipe()}
 * @param wrapped   the same key encrypted by the vault; safe to store in the database
 */
public record DataKey(byte[] plaintext, String wrapped) {

    /** Overwrite the raw key bytes so they don't linger in memory. */
    public void wipe() {
        Arrays.fill(plaintext, (byte) 0);
    }
}
