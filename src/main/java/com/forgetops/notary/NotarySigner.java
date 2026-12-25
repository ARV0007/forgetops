package com.forgetops.notary;

/** Day 14: signs for the Notary. The private key never leaves the implementation (OpenBao, in the app). */
public interface NotarySigner {

    /** keyId: fingerprint of publicKey. publicKey: raw 32 bytes, Base64. signature: 64 bytes, Base64. */
    record Signed(String keyId, String publicKey, String signature) {
    }

    Signed sign(byte[] message);

    /** The key that would sign right now. */
    String currentKeyId();
}
