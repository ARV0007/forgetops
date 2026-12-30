package com.forgetops.security;

import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.io.IOException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Day S: the pieces behind the access rules, one by one. */
class SecurityPartsTest {

    private static final String KEY = "0123456789abcdef0123456789abcdef-ravi";

    // ---------------------------------------------------------------- API keys (items 3, 9, 13, 18)

    @Test
    void onlyTheHashIsConfiguredAndTheKeyFindsItsCaller() {
        ApiKeyRegistry keys = ApiKeyRegistry.parse("agent-ravi:OPERATOR:" + ApiKeyRegistry.sha256Hex(KEY)
                + ", dpo-meera:APPROVER+LEGAL:" + ApiKeyRegistry.sha256Hex(KEY + "-meera"));

        assertThat(keys.lookup(KEY)).hasValueSatisfying(c -> {
            assertThat(c.name()).isEqualTo("agent-ravi");
            assertThat(c.roles()).containsExactly(Role.OPERATOR);
        });
        assertThat(keys.lookup(KEY + "-meera").orElseThrow().roles()).containsExactlyInAnyOrder(Role.APPROVER, Role.LEGAL);
        assertThat(keys.lookup(KEY + "x")).isEmpty();
        assertThat(keys.lookup("short")).isEmpty();                    // too short to be one of our keys
        assertThat(keys.lookup(null)).isEmpty();
    }

    @Test
    void aMistakeInTheKeyConfigStopsTheAppWithoutPrintingAnySecret() {
        assertThatThrownBy(() -> ApiKeyRegistry.parse("agent-ravi:OPERATOR:" + KEY))
                .hasMessageContaining("SHA-256").hasMessageNotContaining(KEY);
        assertThatThrownBy(() -> ApiKeyRegistry.parse("agent-ravi:SUPERUSER:" + ApiKeyRegistry.sha256Hex(KEY)))
                .hasMessageContaining("unknown role");
        assertThatThrownBy(() -> ApiKeyRegistry.parse("a-b:OPERATOR:" + ApiKeyRegistry.sha256Hex(KEY) + ",a-b:ADMIN:"
                + ApiKeyRegistry.sha256Hex(KEY + "2"))).hasMessageContaining("Two API key entries");
        assertThatThrownBy(() -> ApiKeyRegistry.parse("ravi:OPERATOR:" + ApiKeyRegistry.sha256Hex(KEY) + ",meera:APPROVER:"
                + ApiKeyRegistry.sha256Hex(KEY))).hasMessageContaining("share one API key");
        assertThatThrownBy(() -> ApiKeyRegistry.parse("just-a-name")).hasMessageContaining("name:ROLE");
        assertThat(ApiKeyRegistry.parse("").isEmpty()).isTrue();
    }

    @Test
    void theCallerNameComesFromTheKeyAndAClaimMustMatchIt() {
        java.security.Principal meera = () -> "dpo-meera";
        assertThat(Caller.resolve(meera, null, "by")).isEqualTo("dpo-meera");
        assertThat(Caller.resolve(meera, "  DPO-Meera ", "by")).isEqualTo("dpo-meera");
        assertThatThrownBy(() -> Caller.resolve(meera, "agent-ravi", "by")).isInstanceOf(Caller.Impersonation.class);
        assertThatThrownBy(() -> Caller.resolve(null, null, "by")).isInstanceOf(IllegalStateException.class);
    }

    // ---------------------------------------------------------------- rate limits (item 16)

    @Test
    void countsResetEveryMinuteAndMemoryStaysBounded() {
        AtomicReference<Instant> now = new AtomicReference<>(Instant.parse("2026-12-24T10:00:05Z"));
        Clock clock = new Clock() {
            @Override public java.time.ZoneId getZone() { return ZoneOffset.UTC; }
            @Override public Clock withZone(java.time.ZoneId zone) { return this; }
            @Override public Instant instant() { return now.get(); }
        };
        RateLimiter limiter = new RateLimiter(clock);
        assertThat(limiter.acquire("k", 2).allowed()).isTrue();
        assertThat(limiter.acquire("k", 2).allowed()).isTrue();
        RateLimiter.Decision third = limiter.acquire("k", 2);
        assertThat(third.allowed()).isFalse();
        assertThat(third.retryAfterSeconds()).isEqualTo(55);
        now.set(Instant.parse("2026-12-24T10:01:00Z"));
        assertThat(limiter.acquire("k", 2).allowed()).isTrue();          // a new minute

        for (int i = 0; i < RateLimiter.MAX_KEYS + 50; i++) {             // an attacker rotating addresses
            limiter.acquire("ip:" + i, 1_000_000);
        }
        assertThat(limiter.used("ip:" + (RateLimiter.MAX_KEYS + 10))).isZero();   // never got its own entry
    }

    @Test
    void anOversizedBodyWithoutADeclaredLengthIsCutOffWhileReading() throws Exception {
        RequestSizeFilter filter = new RequestSizeFilter(100);
        MockHttpServletRequest chunked = new MockHttpServletRequest("POST", "/api/v1/company/chat") {
            @Override
            public long getContentLengthLong() {
                return -1;                                                // chunked: length unknown up front
            }
        };
        chunked.setContent("x".repeat(500).getBytes());
        AtomicReference<Throwable> thrown = new AtomicReference<>();
        filter.doFilter(chunked, new MockHttpServletResponse(), (req, res) -> {
            try {
                ((HttpServletRequest) req).getInputStream().readAllBytes();
            } catch (IOException e) {
                thrown.set(e);
            }
        });
        assertThat(thrown.get()).isInstanceOf(RequestSizeFilter.TooLarge.class);

        MockHttpServletRequest declared = new MockHttpServletRequest("POST", "/x");
        declared.setContent("x".repeat(500).getBytes());
        MockHttpServletResponse response = new MockHttpServletResponse();
        filter.doFilter(declared, response, (req, res) -> {
            throw new AssertionError("must not reach the application");
        });
        assertThat(response.getStatus()).isEqualTo(413);
    }

    @Test
    void onlyLlmRoutesCountAsExpensive() {
        assertThat(RateLimitFilter.expensive("POST", "/api/v1/company/chat")).isTrue();
        assertThat(RateLimitFilter.expensive("GET", "/api/v1/subjects/abc/paraphrases")).isTrue();
        assertThat(RateLimitFilter.expensive("POST", "/api/v1/golden/day9/runs")).isTrue();
        assertThat(RateLimitFilter.expensive("GET", "/api/v1/subjects/abc/erasure")).isFalse();
        assertThat(RateLimitFilter.expensive("GET", "/api/v1/company/chat")).isFalse();
    }

    // ---------------------------------------------------------------- production guard (items 3, 13, 30)

    @Test
    void theProdProfileRefusesEveryDevShortcutAndNamesNoValues() {
        MockEnvironment dev = new MockEnvironment()
                .withProperty("forgetops.keyvault.provider", "in-memory")
                .withProperty("forgetops.keyvault.openbao-token", ProductionSafetyCheck.DEV_BAO_TOKEN)
                .withProperty("spring.datasource.password", ProductionSafetyCheck.DEV_DB_PASSWORD)
                .withProperty("forgetops.company.suppression-pepper", ProductionSafetyCheck.DEV_PEPPER)
                .withProperty("forgetops.saga.crash-after-step", "SHRED_KEY")
                .withProperty("forgetops.chaos.ghost-vector", "true")
                .withProperty("forgetops.chaos.stale-model", "true")
                .withProperty("forgetops.chaos.relay-crash", "true")
                .withProperty("forgetops.chaos.chatty-traces", "true")
                .withProperty("forgetops.events.enabled", "true")
                .withProperty("forgetops.events.security-protocol", "PLAINTEXT")
                .withProperty("forgetops.chaos.lying-eraser", "agent.memory");      // Day 12
        dev.setActiveProfiles("prod");

        List<String> problems = ProductionSafetyCheck.problems(dev);

        assertThat(problems).hasSize(13).anyMatch(p -> p.contains("OPENBAO_SECRET_ID")).anyMatch(p -> p.contains("OPENBAO_TOKEN")).anyMatch(p -> p.contains("SASL_SSL")).anyMatch(p -> p.contains("FORGETOPS_CHAOS_STALE_MODEL")).anyMatch(p -> p.contains("FORGETOPS_CHAOS_GHOST_VECTOR")).anyMatch(p -> p.contains("FORGETOPS_CHAOS_LYING_ERASER"));
        assertThat(String.join("\n", problems)).doesNotContain(ProductionSafetyCheck.DEV_BAO_TOKEN,
                ProductionSafetyCheck.DEV_PEPPER, "=forgetops");
        assertThatThrownBy(() -> new ProductionSafetyCheck(dev).check()).hasMessageContaining("Refusing to start");
    }

    /** Day 22: with the real files. An old line in application-prod.yml demanded a token that no longer exists. */
    @Test
    void theRealSettingsFilesListWhatIsMissingAndAcceptWhatTheClusterProvides() throws Exception {
        List<String> missing = ProductionSafetyCheck.problems(realFiles(java.util.Map.of()));
        assertThat(missing).anyMatch(p -> p.contains("OPENBAO_SECRET_ID")).anyMatch(p -> p.contains("DB_PASSWORD"))
                .anyMatch(p -> p.contains("FORGETOPS_SUPPRESSION_PEPPER")).anyMatch(p -> p.contains("FORGETOPS_API_KEYS"))
                .noneMatch(p -> p.contains("OPENBAO_TOKEN"));

        // The four from deploy/secrets.sh and the one setting from the chart that matters here
        MockEnvironment cluster = realFiles(java.util.Map.of("OPENBAO_SECRET_ID", "s".repeat(64), "DB_PASSWORD", "p".repeat(64),
                "FORGETOPS_SUPPRESSION_PEPPER", "x".repeat(64), "FORGETOPS_API_KEYS", "ops:ADMIN:" + "a".repeat(64),
                "FORGETOPS_EVENTS_TRANSPORT", "direct"));
        assertThat(ProductionSafetyCheck.problems(cluster)).isEmpty();
    }

    private static MockEnvironment realFiles(java.util.Map<String, String> variables) throws Exception {
        MockEnvironment env = new MockEnvironment();
        variables.forEach(env::setProperty);
        env.setActiveProfiles("prod");
        var loader = new org.springframework.boot.env.YamlPropertySourceLoader();
        for (String file : List.of("application-prod.yml", "application.yml")) {
            loader.load(file, new org.springframework.core.io.ClassPathResource(file)).forEach(env.getPropertySources()::addLast);
        }
        return env;
    }

    @Test
    void aProperProdConfigStartsAndTheDevProfileIsNotChecked() {
        MockEnvironment prod = new MockEnvironment()
                .withProperty("forgetops.keyvault.provider", "openbao")
                .withProperty("forgetops.keyvault.openbao-secret-id", "s".repeat(40))
                .withProperty("spring.datasource.password", "a-real-password")
                .withProperty("forgetops.company.suppression-pepper", "x".repeat(40))
                .withProperty("forgetops.security.api-keys", "ops:OPERATOR:" + "a".repeat(64));
        prod.setActiveProfiles("prod");
        assertThat(ProductionSafetyCheck.problems(prod)).isEmpty();
        new ProductionSafetyCheck(prod).check();

        MockEnvironment laptop = new MockEnvironment().withProperty("forgetops.keyvault.provider", "in-memory");
        new ProductionSafetyCheck(laptop).check();                        // dev: allowed
    }
}
