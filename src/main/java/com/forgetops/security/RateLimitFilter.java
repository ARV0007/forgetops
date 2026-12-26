package com.forgetops.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Per-caller limits, after authentication. Routes that call the LLM (slow, and a cost in production)
 * get their own, much smaller budget. Requests without a key are limited per address on the public receipt
 * checker (Day 15); everywhere else they get 401 anyway, and wrong keys are limited by ApiKeyAuthenticationFilter.
 * Behind a reverse proxy, configure server.forward-headers-strategy, or everyone shares the proxy's address.
 */
public class RateLimitFilter extends OncePerRequestFilter {

    /** method + path patterns of the routes that make LLM calls */
    static final List<Pattern> EXPENSIVE = List.of(
            Pattern.compile("POST /api/v1/company/chat"),
            Pattern.compile("POST /api/v1/company/summaries"),
            Pattern.compile("POST /api/v1/counsel/interpret"),
            Pattern.compile("POST /api/v1/counsel/ask"),
            Pattern.compile("POST /api/v1/subjects/[^/]+/attacks"),
            Pattern.compile("POST /api/v1/cartographer/discover"),
            Pattern.compile("POST /api/v1/golden/[^/]+/runs"),
            Pattern.compile("GET /api/v1/subjects/[^/]+/paraphrases"),
            Pattern.compile("POST /api/v1/forensics/ghost-scan"));

    /** Reachable without a key. SecurityConfig permits exactly these. */
    static final Set<String> PUBLIC = Set.of("/verify", "/api/v1/public/log");

    private final RateLimiter limiter;
    private final int expensivePerMinute;
    private final int defaultPerMinute;
    private final int publicPerMinute;

    public RateLimitFilter(RateLimiter limiter, int expensivePerMinute, int defaultPerMinute,
                           int publicPerMinute) {
        this.limiter = limiter;
        this.expensivePerMinute = expensivePerMinute;
        this.defaultPerMinute = defaultPerMinute;
        this.publicPerMinute = publicPerMinute;
    }

    static boolean expensive(String method, String path) {
        String route = method + " " + path;
        return EXPENSIVE.stream().anyMatch(p -> p.matcher(route).matches());
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null || !auth.isAuthenticated() || "anonymousUser".equals(auth.getPrincipal())) {
            if (PUBLIC.contains(request.getRequestURI())) {
                RateLimiter.Decision d = limiter.acquire("public:" + request.getRemoteAddr(), publicPerMinute);
                if (!d.allowed()) {
                    response.setHeader("Retry-After", String.valueOf(d.retryAfterSeconds()));
                    Problems.write(response, 429, "Too Many Requests", "Too many requests this minute; try again later");
                    return;
                }
            }
            chain.doFilter(request, response);
            return;
        }
        boolean costly = expensive(request.getMethod(), request.getRequestURI());
        RateLimiter.Decision d = costly
                ? limiter.acquire("caller:" + auth.getName() + ":llm", expensivePerMinute)
                : limiter.acquire("caller:" + auth.getName(), defaultPerMinute);
        if (!d.allowed()) {
            response.setHeader("Retry-After", String.valueOf(d.retryAfterSeconds()));
            Problems.write(response, 429, "Too Many Requests",
                    costly ? "Too many model calls this minute; try again later" : "Too many requests this minute; try again later");
            return;
        }
        response.setHeader("X-RateLimit-Remaining", String.valueOf(d.remaining()));
        chain.doFilter(request, response);
    }
}
