package com.forgetops.security;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.AnonymousAuthenticationFilter;
import org.springframework.security.web.context.SecurityContextHolderFilter;
import org.springframework.security.web.header.writers.ReferrerPolicyHeaderWriter.ReferrerPolicy;

import java.time.Clock;

import static com.forgetops.security.Role.ADMIN;
import static com.forgetops.security.Role.AGENT;
import static com.forgetops.security.Role.APPROVER;
import static com.forgetops.security.Role.COMPANY;
import static com.forgetops.security.Role.LEGAL;
import static com.forgetops.security.Role.OPERATOR;

/**
 * Who may call what. DENY BY DEFAULT: a route that is not listed below answers 403 even to a valid key,
 * so a new endpoint is closed until someone decides who may use it.
 *
 * Choices, and why:
 *  - API keys in a header, per caller, roles from config. ForgetOps is called by services and a few
 *    back-office people, not by the public. (An OIDC login, e.g. Keycloak, is the upgrade path for people.)
 *  - Stateless: no session, no cookie. So there is no ambient credential a malicious site could ride on,
 *    which is what CSRF needs; CSRF protection is therefore off, on purpose (and tested).
 *  - CORS stays closed: no Access-Control-Allow-Origin is ever sent, so browsers on other sites can't read
 *    responses. The one page (/verify, Day 15) comes from this same origin and needs no exception.
 *  - Strict security headers on every response. /verify replaces the content policy with its own, which
 *    allows exactly its own script and style, by hash (VerifyPageController).
 */
@Configuration
@EnableWebSecurity
public class SecurityConfig {

    private static final Logger log = LoggerFactory.getLogger(SecurityConfig.class);

    /** Read-only views of plans, lineage and decisions: every back-office role. */
    private static final String[] READERS = {OPERATOR.name(), APPROVER.name(), LEGAL.name(), ADMIN.name()};

    @Bean
    ApiKeyRegistry apiKeyRegistry(SecurityProperties props) {
        ApiKeyRegistry registry = ApiKeyRegistry.parse(props.apiKeys());
        if (registry.isEmpty()) {
            log.warn("No API keys configured (FORGETOPS_API_KEYS): every API call will be refused with 401");
        } else {
            log.info("{} API key(s) configured", registry.size());
        }
        return registry;
    }

    @Bean
    RateLimiter rateLimiter() {
        return new RateLimiter(Clock.systemUTC());
    }

    @Bean
    SecurityFilterChain api(HttpSecurity http, ApiKeyRegistry keys, RateLimiter limiter, SecurityProperties props)
            throws Exception {
        ApiKeyAuthenticationFilter apiKeys = new ApiKeyAuthenticationFilter(keys, limiter, props.failedKeysPerMinute());
        http
                .csrf(AbstractHttpConfigurer::disable)
                .cors(AbstractHttpConfigurer::disable)
                .httpBasic(AbstractHttpConfigurer::disable)
                .formLogin(AbstractHttpConfigurer::disable)
                .logout(AbstractHttpConfigurer::disable)
                .requestCache(AbstractHttpConfigurer::disable)
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .headers(h -> h
                        .contentSecurityPolicy(c -> c.policyDirectives("default-src 'none'; frame-ancestors 'none'"))
                        .frameOptions(f -> f.deny())
                        .referrerPolicy(r -> r.policy(ReferrerPolicy.NO_REFERRER))
                        .permissionsPolicyHeader(p -> p.policy("camera=(), microphone=(), geolocation=()")))
                .exceptionHandling(e -> e
                        .authenticationEntryPoint((req, res, ex) ->
                                Problems.write(res, 401, "Unauthorized", "Send a valid API key in the X-API-Key header"))
                        .accessDeniedHandler((req, res, ex) ->
                                Problems.write(res, 403, "Forbidden", "Your API key does not allow this action")))
                .addFilterBefore(new RequestSizeFilter(props.maxBodyBytes()), SecurityContextHolderFilter.class)
                .addFilterBefore(apiKeys, AnonymousAuthenticationFilter.class)
                .addFilterAfter(new RateLimitFilter(limiter, props.expensivePerMinute(), props.defaultPerMinute(),
                                props.publicPerMinute()),
                        AnonymousAuthenticationFilter.class)
                .authorizeHttpRequests(a -> a
                        // Liveness for scripts and orchestrators; shows only UP/DOWN, never details.
                        .requestMatchers(HttpMethod.GET, "/actuator/health", "/actuator/health/**").permitAll()
                        .requestMatchers("/error").permitAll()
                        // Day 15: the receipt checker is for the public. Nothing personal: a page, public keys, hashes.
                        .requestMatchers(HttpMethod.GET, RateLimitFilter.PUBLIC.toArray(String[]::new)).permitAll()
                        .requestMatchers(HttpMethod.GET, "/actuator/info").hasAnyRole(OPERATOR.name(), ADMIN.name())

                        // The protected company's service account (its own API + the ForgetOps SDK boundary).
                        .requestMatchers("/api/v1/company/**").hasRole(COMPANY.name())
                        .requestMatchers(HttpMethod.POST, "/api/v1/subjects", "/api/v1/subjects/*/records",
                                "/api/v1/passports", "/api/v1/passports/derive").hasAnyRole(COMPANY.name(), ADMIN.name())

                        // Break-glass: these bypass the saga (no plan, no four-eyes approval).
                        .requestMatchers(HttpMethod.POST, "/api/v1/subjects/*/shred", "/api/v1/subjects/*/erase/vectors",
                                "/api/v1/forensics/ghost-scan").hasRole(ADMIN.name())
                        // Day 14: sign certificates that were issued while the vault was down.
                        .requestMatchers(HttpMethod.POST, "/api/v1/log/pending").hasRole(ADMIN.name())
                        // Day 20: compare the key vault with our records; it may destroy a resurrected key again.
                        .requestMatchers(HttpMethod.POST, "/api/v1/keys/audit").hasRole(ADMIN.name())
                        // Day 23: rewrites every table; short locks for everybody.
                        .requestMatchers(HttpMethod.POST, "/api/v1/storage/sweep").hasRole(ADMIN.name())
                        // Day 17: someone who can fix things looks at messages nobody could apply.
                        .requestMatchers(HttpMethod.POST, "/api/v1/lineage/events/dead-letters/*/resolve").hasRole(ADMIN.name())

                        // Four-eyes: only approvers decide (and never on their own request: ErasureService).
                        .requestMatchers(HttpMethod.POST, "/api/v1/subjects/*/erasure/approve",
                                "/api/v1/subjects/*/erasure/reject", "/api/v1/subjects/*/erasure/retry")
                        .hasRole(APPROVER.name())

                        // Legal holds.
                        .requestMatchers(HttpMethod.POST, "/api/v1/subjects/*/holds", "/api/v1/holds/*/release")
                        .hasRole(LEGAL.name())

                        // Privacy operations.
                        .requestMatchers(HttpMethod.POST, "/api/v1/subjects/*/erasure", "/api/v1/subjects/*/shadows/adopt",
                                "/api/v1/cartographer/discover", "/api/v1/golden/*/runs").hasRole(OPERATOR.name())
                        .requestMatchers(HttpMethod.POST, "/api/v1/counsel/interpret").hasAnyRole(OPERATOR.name(), LEGAL.name())
                        // Decrypted personal data and LLM look-alike searches: the narrowest set.
                        .requestMatchers(HttpMethod.GET, "/api/v1/subjects/*/records", "/api/v1/subjects/*/records/raw",
                                "/api/v1/subjects/*/paraphrases").hasRole(OPERATOR.name())

                        // Day 11: the MCP endpoint (read-only tools) for AI agents, and Counsel explaining its rules.
                        .requestMatchers("/mcp").hasAnyRole(AGENT.name(), OPERATOR.name())
                        .requestMatchers(HttpMethod.POST, "/api/v1/counsel/ask")
                        .hasAnyRole(OPERATOR.name(), APPROVER.name(), LEGAL.name())
                        // Day 12: a baseline attack (many model calls) is an operator's tool; reports are readable.
                        .requestMatchers(HttpMethod.POST, "/api/v1/subjects/*/attacks").hasRole(OPERATOR.name())

                        // Read-only views.
                        .requestMatchers(HttpMethod.GET,
                                "/api/v1/subjects", "/api/v1/subjects/*",
                                "/api/v1/subjects/*/lineage", "/api/v1/subjects/*/lineage.mmd",
                                "/api/v1/subjects/*/erasure", "/api/v1/subjects/*/erasure/retention",
                                "/api/v1/subjects/*/counsel", "/api/v1/subjects/*/holds",
                                "/api/v1/subjects/*/shadows", "/api/v1/subjects/*/evidence", "/api/v1/subjects/*/attacks",
                                "/api/v1/subjects/*/certificates", "/api/v1/certificates/*/receipt",
                                "/api/v1/lineage/events", "/api/v1/lineage/events/dead-letters",
                                "/api/v1/log/head", "/api/v1/log/consistency", "/api/v1/log/audit",
                                "/api/v1/keys/incidents", "/api/v1/storage/sweep",
                                "/api/v1/counsel/policy", "/api/v1/counsel/rulebook", "/api/v1/stores", "/api/v1/copies",
                                "/api/v1/passports/*/descendants", "/api/v1/cartographer/locations")
                        .hasAnyRole(READERS)

                        .anyRequest().denyAll());
        return http.build();
    }
}
