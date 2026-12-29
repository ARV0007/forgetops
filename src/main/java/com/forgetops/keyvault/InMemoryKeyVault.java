package com.forgetops.keyvault;

import com.forgetops.crypto.CryptoException;
import com.forgetops.crypto.EnvelopeCipher;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Base64;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

/**
 * Key vault that keeps master keys inside the JVM. Behaves like OpenBao for tests,
 * but everything vanishes when the process stops, so never use it for real data.
 */
public class InMemoryKeyVault implements KeyVault {

    private static final String PREFIX = "mem:v1:";

    private final Map<String, byte[]> masterKeys = new ConcurrentHashMap<>();

    @Override
    public void createKey(String keyName) {
        masterKeys.putIfAbsent(keyName, EnvelopeCipher.newKey());
    }

    @Override
    public DataKey generateDataKey(String keyName) {
        byte[] master = master(keyName);
        byte[] dataKey = EnvelopeCipher.newKey();
        byte[] wrapped = EnvelopeCipher.encrypt(master, dataKey, aad(keyName));
        return new DataKey(dataKey, PREFIX + Base64.getEncoder().encodeToString(wrapped));
    }

    @Override
    public byte[] unwrapDataKey(String keyName, String wrappedDataKey) {
        byte[] master = master(keyName);
        if (wrappedDataKey == null || !wrappedDataKey.startsWith(PREFIX)) {
            throw new CryptoException("Not a data key wrapped by the in-memory vault");
        }
        byte[] wrapped = Base64.getDecoder().decode(wrappedDataKey.substring(PREFIX.length()));
        return EnvelopeCipher.decrypt(master, wrapped, aad(keyName));
    }

    @Override
    public void destroyKey(String keyName) {
        byte[] removed = masterKeys.remove(keyName);
        if (removed != null) {
            Arrays.fill(removed, (byte) 0);
        }
    }

    @Override
    public boolean keyExists(String keyName) {
        return masterKeys.containsKey(keyName);
    }

    @Override
    public Set<String> keyNames(String prefix) {
        return masterKeys.keySet().stream().filter(k -> k.startsWith(prefix)).collect(Collectors.toSet());
    }

    @Override
    public String providerName() {
        return "in-memory";
    }

    private byte[] master(String keyName) {
        byte[] key = masterKeys.get(keyName);
        if (key == null) {
            throw new KeyShreddedException(keyName);
        }
        return key;
    }

    private static byte[] aad(String keyName) {
        return keyName.getBytes(StandardCharsets.UTF_8);
    }
}
