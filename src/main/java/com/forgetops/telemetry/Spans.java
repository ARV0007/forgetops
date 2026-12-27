package com.forgetops.telemetry;

import io.opentelemetry.api.OpenTelemetry;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanBuilder;
import io.opentelemetry.api.trace.SpanContext;
import io.opentelemetry.api.trace.SpanKind;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.api.trace.TraceFlags;
import io.opentelemetry.api.trace.TraceState;
import io.opentelemetry.api.trace.Tracer;
import io.opentelemetry.context.Context;
import io.opentelemetry.context.Scope;
import org.slf4j.MDC;

import java.time.Instant;
import java.util.concurrent.ExecutorService;
import java.util.function.Function;

/**
 * Day 18: the only way ForgetOps writes traces. A span is one bar on the timeline: "this piece of work, from
 * here to there". Spans started inside another become its children.
 *
 * Static, because a trace crosses every layer and nobody wants a Tracer in forty constructors. Does nothing
 * until TelemetryConfig switches it on, so tests and other setups need no tracing at all.
 *
 * It takes fields only from Attr, and of an error only its class name: messages like "no record for Priya
 * Sharma" are how personal data usually ends up in traces.
 */
public final class Spans {

    /** What the work may say about itself. */
    public static final class Now {
        private final Span span;

        private Now(Span span) {
            this.span = span;
        }

        public Now put(Attr a, String value) {
            if (value != null && a.allows(value)) {
                span.setAttribute(a.key(), value);
            }
            return this;
        }

        public Now put(Attr a, long value) {
            if (a.allows(value)) {
                span.setAttribute(a.key(), value);
            }
            return this;
        }

        /** For names only known at the end, like the route of a request. */
        public Now rename(String name) {
            span.updateName(name);
            return this;
        }

        public Now failed() {
            span.setStatus(StatusCode.ERROR);
            return this;
        }
    }

    private static volatile Tracer tracer = OpenTelemetry.noop().getTracer("forgetops");
    private static volatile boolean careless;
    /** Set by TracePropagator on Temporal's threads: the erasure this thread works for. */
    private static final ThreadLocal<String> INHERITED = new ThreadLocal<>();

    private Spans() {
    }

    static void use(Tracer t, boolean carelessDeveloper) {
        tracer = t;
        careless = carelessDeveloper;
    }

    public static <T> T in(String name, Function<Now, T> work) {
        return in(name, SpanKind.INTERNAL, work);
    }

    /** A call to another system (the language model): Jaeger shows it as a client call. */
    public static <T> T calling(String name, Function<Now, T> work) {
        return in(name, SpanKind.CLIENT, work);
    }

    static <T> T in(String name, SpanKind kind, Function<Now, T> work) {
        Span span = tracer.spanBuilder(name).setSpanKind(kind).setParent(parent()).startSpan();
        String before = MDC.get("traceId");
        try (Scope scope = span.makeCurrent()) {
            if (span.getSpanContext().isValid()) {
                MDC.put("traceId", span.getSpanContext().getTraceId());     // the log line and the trace find each other
            }
            return work.apply(new Now(span));
        } catch (RuntimeException | Error e) {
            span.setStatus(StatusCode.ERROR);
            new Now(span).put(Attr.ERROR_TYPE, e.getClass().getSimpleName());
            throw e;
        } finally {
            if (before == null) {
                MDC.remove("traceId");
            } else {
                MDC.put("traceId", before);
            }
            span.end();
        }
    }

    /** Time that has already passed without any work: waiting for a human. */
    public static void waited(String name, String traceparent, Instant since, Function<Now, Now> about) {
        SpanBuilder b = tracer.spanBuilder(name).setParent(contextOf(traceparent)).setStartTimestamp(since);
        Span span = b.startSpan();
        about.apply(new Now(span));
        span.end();
    }

    /** Hands the current trace on to the threads that do the work. */
    public static ExecutorService carrying(ExecutorService executor) {
        return Context.taskWrapping(executor);
    }

    // ------------------------------------------------------------------ across processes

    /** "00-{trace id}-{span id}-{flags}" (W3C Trace Context), or null outside any trace. */
    public static String traceparent() {
        SpanContext c = Span.current().getSpanContext();
        return c.isValid() ? "00-" + c.getTraceId() + "-" + c.getSpanId() + "-" + c.getTraceFlags().asHex() : INHERITED.get();
    }

    static void inherit(String traceparent) {
        if (traceparent == null) {
            INHERITED.remove();
        } else {
            INHERITED.set(traceparent);
        }
    }

    public static String traceId(String traceparent) {
        return traceparent == null || traceparent.length() != 55 ? null : traceparent.substring(3, 35);
    }

    private static Context parent() {
        return Span.current().getSpanContext().isValid() ? Context.current() : contextOf(INHERITED.get());
    }

    private static Context contextOf(String traceparent) {
        String[] p = traceparent == null ? new String[0] : traceparent.split("-");
        if (p.length != 4) {
            return Context.root();
        }
        SpanContext c = SpanContext.createFromRemoteParent(p[1], p[2], TraceFlags.fromHex(p[3], 0), TraceState.getDefault());
        return c.isValid() ? Context.root().with(Span.wrap(c)) : Context.root();
    }

    /**
     * Chaos only (FORGETOPS_CHAOS_CHATTY_TRACES): the colleague who, while debugging, writes the whole prompt into
     * the trace in every way there is. PrivacyGuard must let none of it out.
     */
    public static void debug(String prompt) {
        if (careless) {
            Span s = Span.current();
            s.setAttribute("debug.prompt", prompt);
            s.setAttribute(Attr.STEP.key(), prompt);
            s.addEvent("prompt: " + prompt);
            s.recordException(new IllegalStateException(prompt));
            s.setStatus(StatusCode.ERROR, prompt);
            s.updateName("chat about " + prompt);
        }
    }
}
