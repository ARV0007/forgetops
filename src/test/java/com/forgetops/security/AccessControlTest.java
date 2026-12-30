package com.forgetops.security;

import com.forgetops.web.ApiExceptionHandler;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Size;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpMethod;
import org.springframework.mock.web.MockServletContext;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.context.support.AnnotationConfigWebApplicationContext;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;

import java.security.Principal;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static com.forgetops.security.Role.ADMIN;
import static com.forgetops.security.Role.AGENT;
import static com.forgetops.security.Role.APPROVER;
import static com.forgetops.security.Role.COMPANY;
import static com.forgetops.security.Role.LEGAL;
import static com.forgetops.security.Role.OPERATOR;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request;

/**
 * Day S: the real SecurityConfig, in a small web context whose endpoints stand in for the real ones at the
 * real paths (a catch-all answers "ok"). So these tests are about one thing: who gets through to what.
 * Items 1, 2, 8 (access control, object access, privilege), 16 (rate limits, size), 19, 20, 22, 30 (CSRF,
 * CORS, sessions, headers) of the audit.
 */
class AccessControlTest {

    private static final Map<String, String> KEYS = Map.of(
            "agent-ravi", "ravi-" + UUID.randomUUID() + UUID.randomUUID(),
            "dpo-meera", "meera-" + UUID.randomUUID() + UUID.randomUUID(),
            "legal-asha", "asha-" + UUID.randomUUID() + UUID.randomUUID(),
            "dukaan-express", "dukaan-" + UUID.randomUUID() + UUID.randomUUID(),
            "ops-admin", "admin-" + UUID.randomUUID() + UUID.randomUUID(),
            "claude-agent", "agent-" + UUID.randomUUID() + UUID.randomUUID());
    private static final Map<String, Role> ROLE_OF = Map.of("agent-ravi", OPERATOR, "dpo-meera", APPROVER,
            "legal-asha", LEGAL, "dukaan-express", COMPANY, "ops-admin", ADMIN, "claude-agent", AGENT);

    private static AnnotationConfigWebApplicationContext context;
    private MockMvc mvc;

    @Configuration
    @EnableWebMvc
    @Import({SecurityConfig.class, ApiExceptionHandler.class, Endpoints.class})
    static class TestApp {
        @Bean
        SecurityProperties securityProperties() {
            StringBuilder config = new StringBuilder();
            KEYS.forEach((name, key) -> config.append(name).append(':').append(ROLE_OF.get(name)).append(':')
                    .append(ApiKeyRegistry.sha256Hex(key)).append(','));
            // tiny limits so the tests can hit them: 3 LLM calls, 200 others, 4 public calls, 3 wrong keys a minute, 1 KB bodies
            return new SecurityProperties(config.toString(), 3, 200, 4, 3, 1024);
        }
    }

    /** Stand-ins: the identity rule on one real-shaped route, "ok" everywhere else. */
    @RestController
    static class Endpoints {
        public record Decision(@Size(max = 100) String by, @Size(max = 20) String reason) {
        }

        @PostMapping("/api/v1/subjects/{id}/erasure/approve")
        public Map<String, String> approve(@Valid @RequestBody Decision d, Principal caller) {
            return Map.of("approvedBy", Caller.resolve(caller, d.by(), "by"));
        }

        @RequestMapping("/**")
        public Map<String, String> anything(Principal caller) {
            return Map.of("caller", caller == null ? "anonymous" : caller.getName());
        }
    }

    @BeforeAll
    static void start() {
        context = new AnnotationConfigWebApplicationContext();
        context.setServletContext(new MockServletContext());
        context.register(TestApp.class);
        context.refresh();
    }

    @AfterAll
    static void stop() {
        context.close();
    }

    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
        limiter().reset();          // every test starts with a full budget
    }

    // ---------------------------------------------------------------- 1. deny by default, who may do what

    /** method, path, the roles that may call it. Every route of the real API is in this table. */
    private static final List<Object[]> ROUTES = List.of(
            route("POST", "/api/v1/company/chat", COMPANY),
            route("POST", "/api/v1/company/invoices", COMPANY),
            route("GET", "/api/v1/company/state", COMPANY),
            route("POST", "/api/v1/company/model/train", COMPANY),
            route("POST", "/api/v1/company/model/classify", COMPANY),
            route("GET", "/api/v1/company/model", COMPANY),
            route("POST", "/api/v1/company/returns", COMPANY),
            route("DELETE", "/api/v1/company/returns/S", COMPANY),
            route("GET", "/api/v1/lineage/events", OPERATOR, APPROVER, LEGAL, ADMIN),
            route("GET", "/api/v1/lineage/events/dead-letters", OPERATOR, APPROVER, LEGAL, ADMIN),
            route("POST", "/api/v1/lineage/events/dead-letters/S/resolve", ADMIN),
            route("POST", "/api/v1/subjects", COMPANY, ADMIN),
            route("POST", "/api/v1/subjects/S/records", COMPANY, ADMIN),
            route("POST", "/api/v1/passports", COMPANY, ADMIN),
            route("POST", "/api/v1/passports/derive", COMPANY, ADMIN),
            route("POST", "/api/v1/subjects/S/shred", ADMIN),
            route("POST", "/api/v1/subjects/S/erase/vectors", ADMIN),
            route("POST", "/api/v1/forensics/ghost-scan", ADMIN),
            route("POST", "/api/v1/subjects/S/erasure", OPERATOR),
            route("POST", "/api/v1/subjects/S/attacks", OPERATOR),
            route("GET", "/api/v1/subjects/S/attacks", OPERATOR, APPROVER, LEGAL, ADMIN),
            route("GET", "/api/v1/subjects/S/certificates", OPERATOR, APPROVER, LEGAL, ADMIN),
            route("GET", "/api/v1/certificates/S/receipt", OPERATOR, APPROVER, LEGAL, ADMIN),
            route("GET", "/api/v1/log/head", OPERATOR, APPROVER, LEGAL, ADMIN),
            route("GET", "/api/v1/log/consistency", OPERATOR, APPROVER, LEGAL, ADMIN),
            route("GET", "/api/v1/log/audit", OPERATOR, APPROVER, LEGAL, ADMIN),
            route("POST", "/api/v1/log/pending", ADMIN),
            route("POST", "/api/v1/keys/audit", ADMIN),
            route("POST", "/api/v1/storage/sweep", ADMIN),
            route("GET", "/api/v1/keys/incidents", OPERATOR, APPROVER, LEGAL, ADMIN),
            route("GET", "/api/v1/storage/sweep", OPERATOR, APPROVER, LEGAL, ADMIN),
            route("POST", "/api/v1/subjects/S/erasure/approve", APPROVER),
            route("POST", "/api/v1/subjects/S/erasure/reject", APPROVER),
            route("POST", "/api/v1/subjects/S/erasure/retry", APPROVER),
            route("POST", "/api/v1/subjects/S/holds", LEGAL),
            route("POST", "/api/v1/holds/H/release", LEGAL),
            route("POST", "/api/v1/subjects/S/shadows/adopt", OPERATOR),
            route("POST", "/api/v1/cartographer/discover", OPERATOR),
            route("POST", "/api/v1/golden/day9/runs", OPERATOR),
            route("POST", "/api/v1/counsel/interpret", OPERATOR, LEGAL),
            route("POST", "/api/v1/counsel/ask", OPERATOR, APPROVER, LEGAL),
            route("POST", "/mcp", AGENT, OPERATOR),
            route("GET", "/mcp", AGENT, OPERATOR),
            route("GET", "/api/v1/subjects/S/records", OPERATOR),
            route("GET", "/api/v1/subjects/S/records/raw", OPERATOR),
            route("GET", "/api/v1/subjects/S/paraphrases", OPERATOR),
            route("GET", "/api/v1/subjects", OPERATOR, APPROVER, LEGAL, ADMIN),
            route("GET", "/api/v1/subjects/S", OPERATOR, APPROVER, LEGAL, ADMIN),
            route("GET", "/api/v1/subjects/S/lineage", OPERATOR, APPROVER, LEGAL, ADMIN),
            route("GET", "/api/v1/subjects/S/lineage.mmd", OPERATOR, APPROVER, LEGAL, ADMIN),
            route("GET", "/api/v1/subjects/S/erasure", OPERATOR, APPROVER, LEGAL, ADMIN),
            route("GET", "/api/v1/subjects/S/erasure/retention", OPERATOR, APPROVER, LEGAL, ADMIN),
            route("GET", "/api/v1/subjects/S/counsel", OPERATOR, APPROVER, LEGAL, ADMIN),
            route("GET", "/api/v1/subjects/S/holds", OPERATOR, APPROVER, LEGAL, ADMIN),
            route("GET", "/api/v1/subjects/S/shadows", OPERATOR, APPROVER, LEGAL, ADMIN),
            route("GET", "/api/v1/subjects/S/evidence", OPERATOR, APPROVER, LEGAL, ADMIN),
            route("GET", "/api/v1/counsel/policy", OPERATOR, APPROVER, LEGAL, ADMIN),
            route("GET", "/api/v1/counsel/rulebook", OPERATOR, APPROVER, LEGAL, ADMIN),
            route("GET", "/api/v1/stores", OPERATOR, APPROVER, LEGAL, ADMIN),
            route("GET", "/api/v1/copies", OPERATOR, APPROVER, LEGAL, ADMIN),
            route("GET", "/api/v1/passports/P/descendants", OPERATOR, APPROVER, LEGAL, ADMIN),
            route("GET", "/api/v1/cartographer/locations", OPERATOR, APPROVER, LEGAL, ADMIN));

    @Test
    void withoutAKeyEveryApiRouteIsRefusedButHealthIsOpen() throws Exception {
        for (Object[] r : ROUTES) {
            assertThat(status(call((String) r[0], (String) r[1], null))).as(r[0] + " " + r[1]).isEqualTo(401);
        }
        assertThat(status(call("GET", "/actuator/health", null))).isEqualTo(200);
    }

    @Test
    void everyRoleReachesExactlyItsOwnRoutes() throws Exception {
        List<String> wrong = new ArrayList<>();
        for (Object[] r : ROUTES) {
            @SuppressWarnings("unchecked") Set<Role> allowed = (Set<Role>) r[2];
            for (String caller : KEYS.keySet()) {
                int expected = allowed.contains(ROLE_OF.get(caller)) ? 200 : 403;
                limiter().reset();  // this test is about roles, not budgets
                int got = status(call((String) r[0], (String) r[1], caller));
                if (got != expected) {
                    wrong.add(caller + " " + r[0] + " " + r[1] + ": " + got + " (expected " + expected + ")");
                }
            }
        }
        assertThat(wrong).isEmpty();
    }

    @Test
    void aRouteNobodyListedIsClosedEvenToTheAdmin() throws Exception {
        for (String caller : KEYS.keySet()) {
            assertThat(status(call("GET", "/api/v1/something-new", caller))).as(caller).isEqualTo(403);
            assertThat(status(call("DELETE", "/api/v1/subjects/S", caller))).as(caller).isEqualTo(403);
            assertThat(status(call("GET", "/actuator/env", caller))).as(caller).isEqualTo(403);
        }
    }

    @Test
    void pathTricksDontSlipPastTheRules() throws Exception {
        // The company may call /company/**; it must not reach decrypted records through a ".." or an encoding.
        for (String path : List.of("/api/v1/company/../subjects/S/records", "/api/v1/company/%2e%2e/subjects/S/records",
                "/api/v1/company%2F..%2Fsubjects/S/records", "/api/v1/company/;x=/../subjects/S/records")) {
            assertThat(status(call("GET", path, "dukaan-express"))).as(path).isNotEqualTo(200);
        }
        // and a trailing slash or an upper-case path doesn't open anything either
        assertThat(status(call("POST", "/api/v1/subjects/S/shred/", "agent-ravi"))).isNotEqualTo(200);
        assertThat(status(call("POST", "/API/V1/SUBJECTS/S/SHRED", "agent-ravi"))).isNotEqualTo(200);
    }

    // ---------------------------------------------------------------- 8. who did it comes from the key

    @Test
    void theApproverIsWhoeverTheKeyBelongsToNotWhatTheBodySays() throws Exception {
        String path = "/api/v1/subjects/S/erasure/approve";
        assertThat(body(send(call("POST", path, "dpo-meera").content("{\"by\":\"dpo-meera\"}")))).contains("\"approvedBy\":\"dpo-meera\"");
        assertThat(body(send(call("POST", path, "dpo-meera").content("{}")))).contains("\"approvedBy\":\"dpo-meera\"");
        MvcResult spoof = send(call("POST", path, "dpo-meera").content("{\"by\":\"agent-ravi\"}"));
        assertThat(spoof.getResponse().getStatus()).isEqualTo(403);
        assertThat(body(spoof)).contains("must be the authenticated caller");
    }

    @Test
    void mcpClientsMaySendTheKeyAsABearerTokenButNothingElseChanges() throws Exception {
        assertThat(status(call("POST", "/mcp", null).header("Authorization", "Bearer " + KEYS.get("claude-agent"))))
                .isEqualTo(200);
        assertThat(status(call("POST", "/mcp", null).header("Authorization", "bearer " + KEYS.get("claude-agent"))))
                .isEqualTo(200);
        // same key, wrong scheme: not a key at all
        assertThat(status(call("POST", "/mcp", null).header("Authorization", "Basic " + KEYS.get("claude-agent"))))
                .isEqualTo(401);
        // a Bearer key keeps its own role: the agent still can't reach the REST API
        assertThat(status(call("GET", "/api/v1/subjects", null).header("Authorization", "Bearer " + KEYS.get("claude-agent"))))
                .isEqualTo(403);
        assertThat(status(call("POST", "/mcp", null).header("Authorization", "Bearer wrong-" + UUID.randomUUID())))
                .isEqualTo(401);
    }

    @Test
    void validationErrorsNameTheFieldButNeverEchoTheValue() throws Exception {
        MvcResult r = send(call("POST", "/api/v1/subjects/S/erasure/approve", "dpo-meera")
                .content("{\"reason\":\"call me on +91 98765 43210 please\"}"));
        assertThat(r.getResponse().getStatus()).isEqualTo(400);
        assertThat(body(r)).contains("reason").doesNotContain("98765");
    }

    // ---------------------------------------------------------------- 9 and 16. wrong keys and rate limits

    @Test
    void wrongKeysAreRefusedAndTooManyFromOneAddressAreBlocked() throws Exception {
        MockHttpServletRequestBuilder wrong = call("GET", "/api/v1/subjects", null)
                .header(ApiKeyAuthenticationFilter.HEADER, "not-a-real-key-" + UUID.randomUUID())
                .with(req -> {
                    req.setRemoteAddr("203.0.113.7");
                    return req;
                });
        for (int i = 0; i < 3; i++) {
            assertThat(send(wrong).getResponse().getStatus()).isEqualTo(401);
        }
        MvcResult blocked = send(wrong);
        assertThat(blocked.getResponse().getStatus()).isEqualTo(429);
        assertThat(blocked.getResponse().getHeader("Retry-After")).isNotBlank();
        // A real key from that same address still works: behind a shared NAT or proxy, an attacker's bad
        // guesses must not lock out the real callers (found by attacking the running app).
        assertThat(status(call("GET", "/api/v1/subjects", "agent-ravi").with(req -> {
            req.setRemoteAddr("203.0.113.7");
            return req;
        }))).isEqualTo(200);
        assertThat(status(call("GET", "/api/v1/subjects", "agent-ravi"))).isEqualTo(200);
    }

    @Test
    void modelCallsHaveTheirOwnSmallBudget() throws Exception {
        String llm = "/api/v1/counsel/interpret";
        for (int i = 0; i < 3; i++) {
            assertThat(status(call("POST", llm, "legal-asha"))).isEqualTo(200);
        }
        MvcResult limited = send(call("POST", llm, "legal-asha"));
        assertThat(limited.getResponse().getStatus()).isEqualTo(429);
        assertThat(limited.getResponse().getHeader("Retry-After")).isNotBlank();
        assertThat(status(call("GET", "/api/v1/counsel/policy", "legal-asha"))).isEqualTo(200);   // normal routes still fine
        assertThat(status(call("POST", llm, "agent-ravi"))).isEqualTo(200);                      // per caller
        // Day 11: asking Counsel is a model call too, and shares the same budget
        assertThat(status(call("POST", "/api/v1/counsel/ask", "legal-asha"))).isEqualTo(429);
    }

    @Test
    void thePublicReceiptCheckerNeedsNoKeyButHasALimitPerAddress() throws Exception {
        assertThat(status(call("GET", "/verify", null))).isEqualTo(200);
        assertThat(status(call("GET", "/api/v1/public/log?since=1", null))).isEqualTo(200);
        // only these two, only GET
        assertThat(status(call("POST", "/api/v1/public/log", null).with(r -> address(r, "203.0.113.10")))).isEqualTo(401);
        assertThat(status(call("GET", "/api/v1/public/other", null))).isEqualTo(401);
        assertThat(status(call("GET", "/verify/x", null))).isEqualTo(401);
        for (int i = 0; i < 2; i++) {
            assertThat(status(call("GET", "/verify", null).with(r -> address(r, "203.0.113.9")))).isEqualTo(200);
        }
        assertThat(status(call("GET", "/api/v1/public/log?since=1", null))).isEqualTo(200);
        assertThat(status(call("GET", "/verify", null))).isEqualTo(200);
        MvcResult limited = send(call("GET", "/verify", null));
        assertThat(limited.getResponse().getStatus()).isEqualTo(429);
        assertThat(limited.getResponse().getHeader("Retry-After")).isNotBlank();
        assertThat(status(call("GET", "/verify", null).with(r -> address(r, "203.0.113.9")))).isEqualTo(200);   // someone else
    }

    private static org.springframework.mock.web.MockHttpServletRequest address(
            org.springframework.mock.web.MockHttpServletRequest r, String ip) {
        r.setRemoteAddr(ip);
        return r;
    }

    @Test
    void aBodyAboveTheLimitIsRefusedBeforeAnyoneReadsIt() throws Exception {
        String big = "{\"by\":\"" + "x".repeat(2000) + "\"}";
        assertThat(status(call("POST", "/api/v1/subjects/S/erasure/approve", "dpo-meera").content(big))).isEqualTo(413);
    }

    // ---------------------------------------------------------------- 19, 20, 22, 30. browsers and headers

    @Test
    void everyResponseCarriesStrictHeadersAndNoSessionCookie() throws Exception {
        MvcResult r = send(call("GET", "/api/v1/subjects", "agent-ravi"));
        var res = r.getResponse();
        assertThat(res.getHeader("X-Content-Type-Options")).isEqualTo("nosniff");
        assertThat(res.getHeader("X-Frame-Options")).isEqualTo("DENY");
        assertThat(res.getHeader("Content-Security-Policy")).isEqualTo("default-src 'none'; frame-ancestors 'none'");
        assertThat(res.getHeader("Referrer-Policy")).isEqualTo("no-referrer");
        assertThat(res.getHeader("Cache-Control")).contains("no-store");
        assertThat(res.getHeader("Set-Cookie")).isNull();
        assertThat(r.getRequest().getSession(false)).isNull();          // stateless: nothing a CSRF could ride on
        // and the 401 for a missing key carries them too
        assertThat(send(call("GET", "/api/v1/subjects", null)).getResponse().getHeader("X-Content-Type-Options")).isEqualTo("nosniff");
    }

    @Test
    void anotherWebsiteGetsNoCorsPermission() throws Exception {
        MvcResult preflight = send(request(HttpMethod.OPTIONS, "/api/v1/subjects")
                .header("Origin", "https://evil.example")
                .header("Access-Control-Request-Method", "GET"));
        assertThat(preflight.getResponse().getHeader("Access-Control-Allow-Origin")).isNull();
        MvcResult read = send(call("GET", "/api/v1/subjects", "agent-ravi").header("Origin", "https://evil.example"));
        assertThat(read.getResponse().getHeader("Access-Control-Allow-Origin")).isNull();
    }

    // ---------------------------------------------------------------- helpers

    private static RateLimiter limiter() {
        return context.getBean(RateLimiter.class);
    }

    private static Object[] route(String method, String path, Role... roles) {
        return new Object[]{method, path, EnumSet.copyOf(List.of(roles))};
    }

    private static MockHttpServletRequestBuilder call(String method, String path, String caller) {
        MockHttpServletRequestBuilder b = request(HttpMethod.valueOf(method), java.net.URI.create(path))
                .contentType("application/json");
        if (method.equals("POST")) {
            b.content("{}");
        }
        if (caller != null) {
            b.header(ApiKeyAuthenticationFilter.HEADER, KEYS.get(caller));
        }
        return b;
    }

    private MvcResult send(MockHttpServletRequestBuilder b) throws Exception {
        return mvc.perform(b).andReturn();
    }

    private int status(MockHttpServletRequestBuilder b) throws Exception {
        return send(b).getResponse().getStatus();
    }

    private static String body(MvcResult r) throws Exception {
        return r.getResponse().getContentAsString();
    }
}
