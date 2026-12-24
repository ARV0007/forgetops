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
import java.util.regex.Pattern;

/**
 * Per-caller limits, after authentication. Routes that call the LLM (slow, and a cost in production)
 * get their own, much smaller budget. Unauthenticated requests are not counted here: they get 401 anyway,
 * and wrong keys are limited per address by ApiKeyAuthenticationFilter.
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

    private final RateLimiter limiter;
    private final int expensivePerMinute;
    private final int defaultPerMinute;

    public RateLimitFilter(RateLimiter limiter, int expensivePerMinute, int defaultPerMinute) {
        this.limiter = limiter;
        this.expensivePerMinute = expensivePerMinute;
        this.defaultPerMinute = defaultPerMinute;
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
