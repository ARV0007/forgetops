package com.forgetops.keyvault;

/** The key this data was locked with has been destroyed, so the data can never be read again. */
public class KeyShreddedException extends RuntimeException {

    private final String keyName;

    public KeyShreddedException(String keyName) {
        super("Key '" + keyName + "' has been destroyed; data encrypted under it is permanently unreadable");
        this.keyName = keyName;
    }

    public String keyName() {
        return keyName;
    }
}
