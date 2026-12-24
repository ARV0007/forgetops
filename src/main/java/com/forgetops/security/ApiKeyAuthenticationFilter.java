package com.forgetops.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.Optional;

/**
 * Reads the X-API-Key header (or, since Day 11, "Authorization: Bearer <key>", which MCP clients send).
 *   no header      -> carries on unauthenticated; the authorization rules answer 401 on anything protected
 *   a wrong key    -> 401 now, and counts against the client's address; too many in a minute -> 429
 *                     (for wrong keys only: a valid key from that address still gets through)
 *   a valid key    -> the caller (name + roles from config) is the authenticated principal
 * The client address is the servlet's remote address. Behind a reverse proxy, configure
 * server.forward-headers-strategy so that address is the real client; X-Forwarded-For is never read here.
 */
public class ApiKeyAuthenticationFilter extends OncePerRequestFilter {

    public static final String HEADER = "X-API-Key";
    private static final Logger log = LoggerFactory.getLogger(ApiKeyAuthenticationFilter.class);

    private final ApiKeyRegistry keys;
    private final RateLimiter limiter;
    private final int failedPerMinute;

    public ApiKeyAuthenticationFilter(ApiKeyRegistry keys, RateLimiter limiter, int failedPerMinute) {
        this.keys = keys;
        this.limiter = limiter;
        this.failedPerMinute = failedPerMinute;
    }

    /** "Bearer <key>" -> the key; anything else -> null. */
    static String bearer(String authorization) {
        if (authorization == null || !authorization.regionMatches(true, 0, "Bearer ", 0, 7)) {
            return null;
        }
        return authorization.substring(7).trim();
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String presented = request.getHeader(HEADER);
        if (presented == null || presented.isEmpty()) {
            presented = bearer(request.getHeader("Authorization"));     // Day 11: MCP clients send this form
        }
        if (presented == null || presented.isEmpty()) {
            chain.doFilter(request, response);
            return;
        }
        Optional<Caller> caller = keys.lookup(presented.trim());
        if (caller.isEmpty()) {
            // Wrong keys are limited per address. A VALID key is never blocked by this: behind a proxy or a
            // shared NAT, one attacker sending bad keys must not lock out every real caller at that address.
            // (Guessing a key is hopeless anyway: they are 256-bit random values.)
            String failures = "failed-key:" + request.getRemoteAddr();
            boolean tooMany = limiter.used(failures) >= failedPerMinute;
            limiter.acquire(failures, Integer.MAX_VALUE);
            if (tooMany) {
                response.setHeader("Retry-After", "60");
                Problems.write(response, 429, "Too Many Requests", "Too many wrong API keys from this address; try again later");
                return;
            }
            log.warn("Rejected an invalid API key from {}", request.getRemoteAddr());
            Problems.write(response, 401, "Unauthorized", "Invalid API key");
            return;
        }
        Caller c = caller.get();
        var token = UsernamePasswordAuthenticationToken.authenticated(c.name(), null,
                c.roles().stream().map(r -> new SimpleGrantedAuthority(r.authority())).toList());
        SecurityContext context = SecurityContextHolder.createEmptyContext();
        context.setAuthentication(token);
        SecurityContextHolder.setContext(context);
        try {
            chain.doFilter(request, response);
        } finally {
            SecurityContextHolder.clearContext();
        }
    }
}
