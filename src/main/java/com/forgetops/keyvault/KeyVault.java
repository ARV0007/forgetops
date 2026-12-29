package com.forgetops.keyvault;

import java.util.Set;

/**
 * Where each person's key lives. Think of it as a bank's locker room:
 * every person gets one locker key, and the bank never lets that key leave the building.
 *
 * Implementations:
 *  - {@link OpenBaoKeyVault}  real vault (OpenBao Transit engine), used when the app runs
 *  - {@link InMemoryKeyVault} keys inside the JVM, used by unit tests
 *  - not OCI Vault (Day 20): Oracle deletes a key after 7 days at the earliest, and until then the deletion can be
 *    cancelled, so "her key is destroyed" would be false for a week. One OCI key can unseal OpenBao instead.
 *
 * Envelope encryption: we never send personal data to the vault. We ask it for a fresh
 * data key, encrypt the data ourselves, and store the data key only in wrapped form.
 */
public interface KeyVault {

    /** Create the master key for one person. */
    void createKey(String keyName);

    /** A fresh data key: plaintext for encrypting now, wrapped form for storing next to the data. */
    DataKey generateDataKey(String keyName);

    /**
     * Turn a stored wrapped data key back into plaintext.
     *
     * @throws KeyShreddedException if the person's key no longer exists
     */
    byte[] unwrapDataKey(String keyName, String wrappedDataKey);

    /** Crypto-shredding: destroy the person's key. Every copy encrypted under it becomes unreadable. */
    void destroyKey(String keyName);

    boolean keyExists(String keyName);

    /** Day 20: the names of all keys that start like this. Names only; a key never leaves the vault. */
    Set<String> keyNames(String prefix);

    String providerName();
}
