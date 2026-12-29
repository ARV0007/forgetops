package com.forgetops.keyvault;

import com.forgetops.common.Http;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.client.ClientHttpRequestInterceptor;
import org.springframework.http.client.ClientHttpResponse;
import org.springframework.web.client.RestClient;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;

/**
 * Day 20: how the app proves to the vault who it is.
 *
 * Until now it carried the vault's root token: a master key to everything, valid for ever. Now it logs in like an
 * employee (AppRole: a role id and a secret id) and gets a badge that is valid for an hour and opens only the doors
 * its job needs (see the policy in docker-compose.yml). A stolen badge expires by itself, and it can't export a
 * key, make a backup or touch the notary's key.
 */
public class OpenBaoLogin {

    private static final Logger log = LoggerFactory.getLogger(OpenBaoLogin.class);

    private final RestClient plain;
    private final String roleId;
    private final String secretId;
    private final Clock clock;
    private String token;
    private Instant renewAt = Instant.MIN;

    OpenBaoLogin(String baseUrl, String roleId, String secretId, Clock clock) {
        this.plain = Http.client(baseUrl, Duration.ofSeconds(15), r -> true).build();
        this.roleId = roleId;
        this.secretId = secretId;
        this.clock = clock;
    }

    /** A client for the vault. With a secret id it logs in; without one it uses the token as it is (local dev). */
    public static RestClient client(KeyVaultProperties props) {
        RestClient.Builder client = Http.client(props.openbaoUrl(), Duration.ofSeconds(15),
                // Asking twice for a key or an answer does no harm; destroying is left to the caller, who checks.
                r -> !"DELETE".equals(r.getMethod().name()));
        if (!props.logsIn()) {
            return client.defaultHeader("X-Vault-Token", props.openbaoToken()).build();
        }
        return client.requestInterceptor(new OpenBaoLogin(props.openbaoUrl(), props.openbaoRoleId(),
                props.openbaoSecretId(), Clock.systemUTC()).badge()).build();
    }

    /**
     * Shows the badge with every request. "Permission denied" can mean that the vault no longer knows it (it expired,
     * or the vault was restored from a backup): log in again and try once more. A second refusal is a real one.
     */
    ClientHttpRequestInterceptor badge() {
        return (request, body, execution) -> {
            String mine = token(null);
            request.getHeaders().set("X-Vault-Token", mine);
            ClientHttpResponse response = execution.execute(request, body);
            if (response.getStatusCode() != HttpStatus.FORBIDDEN) {
                return response;
            }
            response.close();
            request.getHeaders().set("X-Vault-Token", token(mine));
            return execution.execute(request, body);
        };
    }

    /** refused = a token the vault didn't accept. If somebody already replaced it, theirs is used. */
    private synchronized String token(String refused) {
        if (token == null || token.equals(refused) || clock.instant().isAfter(renewAt)) {
            Map<?, ?> answer = plain.post().uri("/v1/auth/approle/login").contentType(MediaType.APPLICATION_JSON)
                    .body(Map.of("role_id", roleId, "secret_id", secretId)).retrieve().body(Map.class);
            if (answer == null || !(answer.get("auth") instanceof Map<?, ?> auth) || auth.get("client_token") == null) {
                throw new IllegalStateException("OpenBao did not accept the app's login");
            }
            token = auth.get("client_token").toString();
            long seconds = ((Number) auth.get("lease_duration")).longValue();
            renewAt = clock.instant().plusSeconds(seconds * 3 / 4);        // a new badge before the old one expires
            log.info("Logged in to the key vault as {} for {} minutes", roleId, seconds / 60);
        }
        return token;
    }
}
