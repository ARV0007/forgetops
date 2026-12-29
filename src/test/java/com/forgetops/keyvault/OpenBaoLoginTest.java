package com.forgetops.keyvault;

import com.forgetops.common.Http;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.web.client.HttpClientErrorException;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Day 20: a badge for an hour instead of a master key for ever. */
class OpenBaoLoginTest {

    private HttpServer vault;
    private final AtomicInteger logins = new AtomicInteger();
    private final Set<String> validTokens = ConcurrentHashMap.newKeySet();
    private volatile boolean keyIsOffLimits;
    private Instant now = Instant.parse("2026-12-29T10:00:00Z");
    private OpenBaoKeyVault keys;

    @BeforeEach
    void setUp() throws Exception {
        vault = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        vault.createContext("/v1/", x -> {
            String body = new String(x.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            String answer;
            int status = 200;
            if (x.getRequestURI().getPath().equals("/v1/auth/approle/login")) {
                boolean right = body.contains("\"role_id\":\"forgetops-app\"") && body.contains("\"secret_id\":\"the-secret\"");
                String token = "badge-" + logins.incrementAndGet();
                validTokens.add(token);
                status = right ? 200 : 400;
                answer = right ? "{\"auth\":{\"client_token\":\"" + token + "\",\"lease_duration\":3600}}" : "{\"errors\":[\"no\"]}";
            } else if (keyIsOffLimits || !validTokens.contains(String.valueOf(x.getRequestHeaders().getFirst("X-Vault-Token")))) {
                status = 403;
                answer = "{\"errors\":[\"permission denied\"]}";
            } else {
                answer = "{\"data\":{\"keys\":[\"forgetops-notary\",\"subject-1\",\"subject-2\"]}}";
            }
            byte[] out = answer.getBytes(StandardCharsets.UTF_8);
            x.getResponseHeaders().set("Content-Type", "application/json");
            x.sendResponseHeaders(status, out.length);
            x.getResponseBody().write(out);
            x.close();
        });
        vault.start();
        keys = vaultWith("the-secret");
    }

    @AfterEach
    void tearDown() {
        vault.stop(0);
    }

    @Test
    void itLogsInOnceAndKeepsTheBadge() {
        assertThat(keys.keyExists("subject-1")).isTrue();
        assertThat(keys.keyNames("subject-")).containsExactlyInAnyOrder("subject-1", "subject-2");

        assertThat(logins).hasValue(1);
    }

    @Test
    void theBadgeIsReplacedBeforeItExpires() {
        keys.keyExists("subject-1");
        now = now.plus(Duration.ofMinutes(44));
        keys.keyExists("subject-1");
        assertThat(logins).hasValue(1);

        now = now.plus(Duration.ofMinutes(2));
        keys.keyExists("subject-1");
        assertThat(logins).hasValue(2);
    }

    /** After a restored backup the vault has never heard of our badge. */
    @Test
    void ifTheVaultNoLongerKnowsTheBadgeItLogsInAgain() {
        keys.keyExists("subject-1");
        validTokens.clear();

        assertThat(keys.keyExists("subject-1")).isTrue();
        assertThat(logins).hasValue(2);
    }

    @Test
    void aRealNoStaysANoAndIsNotAskedForEver() {
        keyIsOffLimits = true;

        assertThatThrownBy(() -> keys.keyExists("forgetops-notary")).isInstanceOf(HttpClientErrorException.Forbidden.class);
        assertThat(logins).hasValue(2);
    }

    @Test
    void aWrongSecretIsAnErrorAndNeverPrinted() {
        assertThatThrownBy(() -> vaultWith("wrong-secret").keyExists("subject-1"))
                .satisfies(e -> assertThat(String.valueOf(e)).doesNotContain("wrong-secret"));
        assertThat(new KeyVaultProperties("openbao", "http://x", "a-token", "role", "the-secret", null).toString())
                .doesNotContain("the-secret", "a-token");
    }

    private OpenBaoKeyVault vaultWith(String secret) {
        String url = "http://127.0.0.1:" + vault.getAddress().getPort();
        Clock clock = new Clock() {
            @Override
            public Instant instant() {
                return now;
            }

            @Override
            public ZoneId getZone() {
                return ZoneOffset.UTC;
            }

            @Override
            public Clock withZone(ZoneId zone) {
                return this;
            }
        };
        return new OpenBaoKeyVault(Http.client(url, Duration.ofSeconds(5), r -> true)
                .requestInterceptor(new OpenBaoLogin(url, "forgetops-app", secret, clock).badge()).build());
    }
}
