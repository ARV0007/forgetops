package com.forgetops.telemetry;

import io.opentelemetry.api.trace.SpanKind;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.servlet.HandlerMapping;

import java.io.IOException;
import java.io.UncheckedIOException;

/**
 * Day 18: a trace for every request that does something. Reading (GET) isn't traced: the scripts and dashboards
 * poll, and that would bury the interesting traces.
 *
 * It runs after the security filters, so only callers with a key get one. A traceparent sent by the caller is
 * ignored: strangers don't get to write into our traces. The route is the pattern ("/subjects/{id}"), never the
 * address itself.
 */
@Component
@Order(Ordered.LOWEST_PRECEDENCE)
public class TracingFilter extends OncePerRequestFilter {

    /** Checked exceptions can't pass through a lambda; unpacked again below. */
    private static final class Wrapped extends RuntimeException {
        Wrapped(ServletException e) {
            super(e);
        }
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return "GET".equals(request.getMethod()) || "HEAD".equals(request.getMethod()) || "OPTIONS".equals(request.getMethod());
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        try {
            Spans.in("request", SpanKind.SERVER, now -> {
                try {
                    chain.doFilter(request, response);
                } catch (IOException e) {
                    throw new UncheckedIOException(e);
                } catch (ServletException e) {
                    throw new Wrapped(e);
                } finally {
                    if (request.getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE) instanceof String route) {
                        now.rename(request.getMethod() + " " + route).put(Attr.HTTP_ROUTE, route);
                    }
                    now.put(Attr.HTTP_METHOD, request.getMethod()).put(Attr.HTTP_STATUS, response.getStatus());
                    if (response.getStatus() >= 500) {
                        now.failed();
                    }
                }
                return null;
            });
        } catch (UncheckedIOException e) {
            throw e.getCause();
        } catch (Wrapped e) {
            throw (ServletException) e.getCause();
        }
    }
}
