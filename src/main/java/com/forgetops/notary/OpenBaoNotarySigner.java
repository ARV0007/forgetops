package com.forgetops.notary;

import com.forgetops.keyvault.KeyVaultProperties;
import com.forgetops.keyvault.OpenBaoLogin;
import org.springframework.http.MediaType;
import org.springframework.web.client.RestClient;

import java.util.Base64;
import java.util.Map;

/**
 * Day 14: the Notary's Ed25519 key inside OpenBao's Transit engine. ForgetOps sends the bytes and gets a
 * signature back; it never sees the private key. Unlike the customers' keys, this one is not deletable
 * (deletion_allowed stays off) and not exportable.
 *
 *  POST /v1/transit/keys/{name}   {"type":"ed25519"}   create (no-op if it exists)
 *  GET  /v1/transit/keys/{name}                        public keys, per version
 *  POST /v1/transit/sign/{name}   {"input": base64}    "vault:v{version}:{signature base64}"
 */
public class OpenBaoNotarySigner implements NotarySigner {

    private final RestClient http;
    private final String keyName;

    public OpenBaoNotarySigner(String baseUrl, String token, String keyName) {
        this(OpenBaoLogin.client(new KeyVaultProperties("openbao", baseUrl, token, null, null, null)), keyName);
    }

    public OpenBaoNotarySigner(RestClient http, String keyName) {
        this.http = http;
        this.keyName = keyName;
    }

    /** OpenBao answers 200/204 for a key that already exists and leaves it alone. */
    public void ensureKey() {
        http.post().uri("/v1/transit/keys/{name}", keyName).contentType(MediaType.APPLICATION_JSON)
                .body(Map.of("type", "ed25519", "exportable", false, "allow_plaintext_backup", false))
                .retrieve().toBodilessEntity();
    }

    @Override
    public Signed sign(byte[] message) {
        ensureKey();                                    // a dev-mode OpenBao forgets its keys when it restarts
        Map<?, ?> data = data(http.post().uri("/v1/transit/sign/{name}", keyName).contentType(MediaType.APPLICATION_JSON)
                .body(Map.of("input", Base64.getEncoder().encodeToString(message))).retrieve().body(Map.class));
        String[] parts = String.valueOf(data.get("signature")).split(":", 3);
        if (parts.length != 3 || !parts[1].startsWith("v")) {
            throw new IllegalStateException("OpenBao returned a signature in an unknown format");
        }
        String publicKey = publicKey(parts[1].substring(1));
        // Never hand out a signature we haven't checked ourselves.
        if (!Ed25519.verify(publicKey, message, parts[2])) {
            throw new IllegalStateException("OpenBao's signature does not match its own public key; nothing was signed");
        }
        return new Signed(Ed25519.keyId(publicKey), publicKey, parts[2]);
    }

    @Override
    public String currentKeyId() {
        ensureKey();
        return Ed25519.keyId(publicKey(null));
    }

    /** version null = the latest. */
    private String publicKey(String version) {
        Map<?, ?> data = data(http.get().uri("/v1/transit/keys/{name}", keyName).retrieve().body(Map.class));
        if (!"ed25519".equals(data.get("type"))) {
            throw new IllegalStateException("The Transit key '" + keyName + "' is not an Ed25519 key");
        }
        String wanted = version != null ? version : String.valueOf(data.get("latest_version"));
        if (data.get("keys") instanceof Map<?, ?> keys && keys.get(wanted) instanceof Map<?, ?> key) {
            return String.valueOf(key.get("public_key"));
        }
        throw new IllegalStateException("OpenBao has no public key for version " + wanted);
    }

    private static Map<?, ?> data(Map<?, ?> response) {
        if (response == null || !(response.get("data") instanceof Map<?, ?> data)) {
            throw new IllegalStateException("OpenBao returned no data");
        }
        return data;
    }
}
