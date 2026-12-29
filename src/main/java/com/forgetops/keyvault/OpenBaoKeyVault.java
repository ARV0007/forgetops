package com.forgetops.keyvault;

import org.springframework.http.MediaType;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;

import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Key vault backed by OpenBao's Transit engine ("encryption as a service").
 * Master keys are created and kept inside OpenBao; they never leave it.
 *
 * Endpoints used (OpenBao keeps Vault's API, including the X-Vault-Token header):
 *  POST   /v1/sys/mounts/transit                 enable the Transit engine (once)
 *  POST   /v1/transit/keys/{name}                create a person's key
 *  POST   /v1/transit/keys/{name}/config         allow it to be deleted later
 *  POST   /v1/transit/datakey/plaintext/{name}   fresh data key (plaintext + wrapped)
 *  POST   /v1/transit/decrypt/{name}             unwrap a stored data key
 *  DELETE /v1/transit/keys/{name}                crypto-shred
 *  GET    /v1/transit/keys/{name}                does the key still exist?
 *  GET    /v1/transit/keys?list=true              names of all keys (Day 20, for the key audit)
 */
public class OpenBaoKeyVault implements KeyVault {

    private final RestClient http;

    public OpenBaoKeyVault(String baseUrl, String token) {
        this(OpenBaoLogin.client(new KeyVaultProperties("openbao", baseUrl, token, null, null, null)));
    }

    /** http: a client that already shows the right token (see OpenBaoLogin). */
    public OpenBaoKeyVault(RestClient http) {
        this.http = http;
    }

    /** Dev-mode OpenBao starts without the Transit engine, so switch it on (no-op if already on). */
    public void ensureTransitEngine() {
        try {
            http.post().uri("/v1/sys/mounts/transit")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(Map.of("type", "transit"))
                    .retrieve()
                    .toBodilessEntity();
        } catch (HttpClientErrorException e) {
            if (!e.getResponseBodyAsString().contains("already in use")) {
                throw e;
            }
        }
    }

    @Override
    public void createKey(String keyName) {
        http.post().uri("/v1/transit/keys/{name}", keyName)
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of("type", "aes256-gcm96"))
                .retrieve()
                .toBodilessEntity();
        // Transit refuses to delete keys unless this flag is set. Without it, no crypto-shredding.
        http.post().uri("/v1/transit/keys/{name}/config", keyName)
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of("deletion_allowed", true))
                .retrieve()
                .toBodilessEntity();
    }

    @Override
    public DataKey generateDataKey(String keyName) {
        try {
            Map<String, Object> data = postForData("/v1/transit/datakey/plaintext/{name}", keyName, Map.of("bits", 256));
            byte[] plaintext = Base64.getDecoder().decode((String) data.get("plaintext"));
            return new DataKey(plaintext, (String) data.get("ciphertext"));
        } catch (HttpClientErrorException e) {
            throw shreddedOr(keyName, e);
        }
    }

    @Override
    public byte[] unwrapDataKey(String keyName, String wrappedDataKey) {
        try {
            Map<String, Object> data = postForData("/v1/transit/decrypt/{name}", keyName, Map.of("ciphertext", wrappedDataKey));
            return Base64.getDecoder().decode((String) data.get("plaintext"));
        } catch (HttpClientErrorException e) {
            throw shreddedOr(keyName, e);
        }
    }

    @Override
    public void destroyKey(String keyName) {
        try {
            http.delete().uri("/v1/transit/keys/{name}", keyName)
                    .retrieve()
                    .toBodilessEntity();
        } catch (HttpClientErrorException.NotFound alreadyGone) {
            // Shredding twice is fine: the goal (key does not exist) is already met.
        }
    }

    @Override
    public boolean keyExists(String keyName) {
        try {
            http.get().uri("/v1/transit/keys/{name}", keyName)
                    .retrieve()
                    .toBodilessEntity();
            return true;
        } catch (HttpClientErrorException.NotFound e) {
            return false;
        }
    }

    @Override
    @SuppressWarnings("unchecked")
    public Set<String> keyNames(String prefix) {
        try {
            Map<String, Object> response = http.get().uri("/v1/transit/keys?list=true").retrieve().body(Map.class);
            if (response == null || !(response.get("data") instanceof Map<?, ?> data) || !(data.get("keys") instanceof List<?> keys)) {
                throw new IllegalStateException("OpenBao did not return a list of keys");     // never take this for "no keys"
            }
            return ((List<String>) keys).stream().filter(k -> k.startsWith(prefix)).collect(Collectors.toSet());
        } catch (HttpClientErrorException.NotFound noKeysAtAll) {
            return Set.of();
        }
    }

    @Override
    public String providerName() {
        return "openbao";
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> postForData(String uri, String keyName, Map<String, Object> body) {
        Map<String, Object> response = http.post().uri(uri, keyName)
                .contentType(MediaType.APPLICATION_JSON)
                .body(body)
                .retrieve()
                .body(Map.class);
        if (response == null || !(response.get("data") instanceof Map<?, ?> data)) {
            throw new IllegalStateException("OpenBao returned no data for " + uri);
        }
        return (Map<String, Object>) data;
    }

    /** OpenBao answers "key not found" with a 4xx; translate that into our own meaning. */
    private RuntimeException shreddedOr(String keyName, HttpClientErrorException e) {
        return keyExists(keyName) ? e : new KeyShreddedException(keyName);
    }
}
