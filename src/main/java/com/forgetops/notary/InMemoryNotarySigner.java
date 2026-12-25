package com.forgetops.notary;

import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.util.Arrays;
import java.util.Base64;

/** Tests and the in-memory vault: a fresh Ed25519 key per start. rotate() makes a new one. */
public class InMemoryNotarySigner implements NotarySigner {

    private KeyPair keys;

    public InMemoryNotarySigner() {
        rotate();
    }

    public final synchronized void rotate() {
        try {
            keys = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    @Override
    public synchronized Signed sign(byte[] message) {
        try {
            Signature s = Signature.getInstance("Ed25519");
            s.initSign(keys.getPrivate());
            s.update(message);
            return new Signed(currentKeyId(), publicKey(), Base64.getEncoder().encodeToString(s.sign()));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    @Override
    public synchronized String currentKeyId() {
        return Ed25519.keyId(publicKey());
    }

    private String publicKey() {
        byte[] x509 = keys.getPublic().getEncoded();
        return Base64.getEncoder().encodeToString(Arrays.copyOfRange(x509, x509.length - 32, x509.length));
    }
}
