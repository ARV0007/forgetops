package com.forgetops.telemetry;

import com.forgetops.ai.OllamaClient;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanKind;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.sdk.common.CompletableResultCode;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.data.SpanData;
import io.opentelemetry.sdk.trace.export.SimpleSpanProcessor;
import io.opentelemetry.sdk.trace.export.SpanExporter;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.servlet.HandlerMapping;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Day 18: traces are complete, connected, and say nothing personal, however hard somebody tries. */
class TelemetryTest {

    private static final String SECRET = "I am Priya Sharma, +91 98765 43210, 14 MG Road, Indore";

    private final List<SpanData> sent = new CopyOnWriteArrayList<>();
    private final PrivacyGuard guard = new PrivacyGuard(new SpanExporter() {
        @Override
        public CompletableResultCode export(Collection<SpanData> spans) {
            sent.addAll(spans);
            return CompletableResultCode.ofSuccess();
        }

        @Override
        public CompletableResultCode flush() {
            return CompletableResultCode.ofSuccess();
        }

        @Override
        public CompletableResultCode shutdown() {
            return CompletableResultCode.ofSuccess();
        }
    });
    private SdkTracerProvider provider;

    @BeforeEach
    void on() {
        provider = TelemetryConfig.provider(SimpleSpanProcessor.create(guard));
        Spans.use(provider.get("test"), false);
    }

    @AfterEach
    void off() {
        Spans.use(io.opentelemetry.api.OpenTelemetry.noop().getTracer("off"), false);
        Spans.inherit(null);
        provider.close();
    }

    // ---------------------------------------------------------------- privacy

    @Test
    void whateverSomebodyWritesIntoASpanOnlyTheListGetsOut() {
        Spans.use(provider.get("test"), true);                      // the chatty colleague
        Spans.in("chat", now -> {
            now.put(Attr.AI_MODEL, "qwen2.5:7b-instruct").put(Attr.AI_INPUT_TOKENS, 120);
            Spans.debug(SECRET);
            return null;
        });
        SpanData s = sent.getFirst();
        assertThat(s.toString()).doesNotContain("Priya", "98765", "MG Road", "Indore");
        assertThat(s.getName()).isEqualTo("(name removed)");
        assertThat(s.getEvents()).isEmpty();
        assertThat(s.getStatus().getStatusCode()).isEqualTo(StatusCode.ERROR);       // that it failed may be known
        assertThat(s.getStatus().getDescription()).isEmpty();
        assertThat(s.getAttributes().asMap()).hasSize(2)
                .containsEntry(AttributeKey.stringKey("gen_ai.request.model"), "qwen2.5:7b-instruct");
        assertThat(guard.dropped()).isEqualTo(6);                   // 2 fields, 2 events, the message, the name
    }

    @Test
    void aFieldOnTheListTakesOnlyValuesThatFit() {
        Spans.in("plan", now -> now.put(Attr.STEP, SECRET).put(Attr.STEP, "SHRED_KEY").put(Attr.SUBJECT, "cust-priya")
                .put(Attr.HTTP_ROUTE, "/api/v1/subjects/Priya Sharma").put(Attr.ERROR_TYPE, "No record for Priya").put(Attr.COPIES, 3));
        assertThat(sent.getFirst().getAttributes().asMap().values()).containsExactlyInAnyOrder("SHRED_KEY", 3L);
        // the same key, but written around the helper and with another type
        Spans.in("plan", now -> Span.current().setAttribute(AttributeKey.stringArrayKey("forgetops.step"), List.of(SECRET)));
        assertThat(sent.getLast().getAttributes().isEmpty()).isTrue();
    }

    @Test
    void namesMadeOfLettersOnlyAreNotGoodEnough() {
        for (String name : List.of("chat about Priya Sharma", "Priya", "agent priya", "POST /api/v1/subjects/Priya",
                "step for Priya", "ask priya", "request 98765")) {
            assertThat(PrivacyGuard.nameAllowed(name)).as(name).isFalse();
        }
        for (String name : List.of("POST /api/v1/subjects/{id}/erasure", "POST /mcp", "step SHRED_KEY", "agent tracer",
                "ask support-agent", "chat", "wait for approval")) {
            assertThat(PrivacyGuard.nameAllowed(name)).as(name).isTrue();
        }
    }

    @Test
    void anErrorIsNamedButNotQuoted() {
        assertThatThrownBy(() -> Spans.in("verify", now -> {
            throw new IllegalStateException("No record for " + SECRET);
        })).hasMessageContaining("Priya");                          // the caller still gets the real error
        SpanData s = sent.getFirst();
        assertThat(s.getStatus().getStatusCode()).isEqualTo(StatusCode.ERROR);
        assertThat(s.getAttributes().get(AttributeKey.stringKey("error.type"))).isEqualTo("IllegalStateException");
        assertThat(s.toString()).doesNotContain("Priya");
    }

    @Test
    void theResourceSaysWhichServiceThisIsAndNothingAboutTheMachine() {
        Spans.in("plan", now -> null);
        assertThat(sent.getFirst().getResource().getAttributes().asMap()).hasSize(1).containsValue("forgetops");
    }

    // ---------------------------------------------------------------- one connected trace

    @Test
    void childrenHangOnTheirParentsAcrossThreadsAndOtherMachines() {
        String[] header = new String[1];
        Spans.in("plan", now -> {
            header[0] = Spans.traceparent();
            var pool = Spans.carrying(Executors.newVirtualThreadPerTaskExecutor());
            try {
                pool.submit(() -> Spans.in("agent cartographer", n -> null)).get();
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
            return null;
        });
        assertThat(Spans.traceparent()).isNull();                   // outside any span
        TracePropagator p = new TracePropagator();
        p.setCurrentContext(p.deserializeContext(p.serializeContext(header[0])));    // another worker, after a crash
        Spans.in("verify", now -> null);
        p.setCurrentContext(p.deserializeContext(p.serializeContext(null)));         // the next job on this thread has no trace
        Spans.in("score", now -> null);

        SpanData child = sent.get(0);
        SpanData plan = sent.get(1);
        SpanData verify = sent.get(2);
        assertThat(child.getParentSpanId()).isEqualTo(plan.getSpanId());
        assertThat(verify.getTraceId()).isEqualTo(plan.getTraceId()).isEqualTo(Spans.traceId(header[0]));
        assertThat(verify.getParentSpanId()).isEqualTo(plan.getSpanId());
        assertThat(sent.get(3).getTraceId()).isNotEqualTo(plan.getTraceId());
    }

    @Test
    void waitingForAPersonIsABarOfItsOwn() {
        String header = Spans.in("plan", now -> Spans.traceparent());
        Instant since = Instant.now().minus(Duration.ofHours(3));
        Spans.waited("wait for approval", header, since, now -> now.put(Attr.WAITED_FOR, "AWAITING_APPROVAL"));
        SpanData s = sent.getLast();
        assertThat(s.getTraceId()).isEqualTo(Spans.traceId(header));
        assertThat(Duration.ofNanos(s.getEndEpochNanos() - s.getStartEpochNanos())).isBetween(Duration.ofHours(3), Duration.ofHours(3).plusMinutes(1));
    }

    @Test
    void aBrokenHeaderStartsANewTraceInsteadOfFailing() {
        for (String bad : List.of("", "hello", "00-zz-zz-01", "00-" + "0".repeat(32) + "-" + "0".repeat(16) + "-01")) {
            Spans.inherit(bad);
            Spans.in("plan", now -> null);
            assertThat(sent.getLast().getParentSpanContext().isValid()).as(bad).isFalse();
        }
    }

    @Test
    void logLinesCarryTheTraceIdOnlyInsideTheTrace() {
        String inside = Spans.in("plan", now -> MDC.get("traceId"));
        assertThat(inside).isEqualTo(sent.getFirst().getTraceId());
        assertThat(MDC.get("traceId")).isNull();
    }

    @Test
    void switchedOffItDoesNothingAndBreaksNothing() {
        off();
        assertThat(Spans.<String>in("plan", now -> now.put(Attr.COPIES, 1) == null ? "?" : "worked")).isEqualTo("worked");
        assertThat(Spans.traceparent()).isNull();
        assertThat(sent).isEmpty();
    }

    // ---------------------------------------------------------------- where it's used

    @Test
    void aModelCallShowsTheModelAndTokensButNotTheConversation() throws Exception {
        HttpServer ollama = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        ollama.createContext("/api/chat", x -> {
            byte[] out = "{\"message\":{\"content\":\"Priya lives at 14 MG Road\"},\"prompt_eval_count\":321,\"eval_count\":12}"
                    .getBytes(StandardCharsets.UTF_8);
            x.getResponseHeaders().add("Content-Type", "application/json");
            x.sendResponseHeaders(200, out.length);
            x.getResponseBody().write(out);
            x.close();
        });
        ollama.start();
        try {
            String answer = new OllamaClient("http://127.0.0.1:" + ollama.getAddress().getPort(), "qwen2.5:7b-instruct", "e",
                    Duration.ofSeconds(5)).chat(List.of(com.forgetops.ai.ChatModel.Message.user(SECRET)));
            assertThat(answer).contains("MG Road");
        } finally {
            ollama.stop(0);
        }
        SpanData s = sent.getFirst();
        assertThat(s.getKind()).isEqualTo(SpanKind.CLIENT);
        assertThat(s.getAttributes().asMap().values()).containsExactlyInAnyOrder("ollama", "chat", "qwen2.5:7b-instruct", 321L, 12L);
        assertThat(s.toString()).doesNotContain("Priya", "MG Road");
    }

    @Test
    void aRequestIsNamedAfterItsRouteAndReadingIsNotTraced() throws Exception {
        TracingFilter filter = new TracingFilter();
        MockHttpServletRequest post = new MockHttpServletRequest("POST", "/api/v1/subjects/" + UUID.randomUUID() + "/erasure");
        post.addHeader("traceparent", "00-" + "a".repeat(32) + "-" + "b".repeat(16) + "-01");
        MockHttpServletResponse response = new MockHttpServletResponse();
        filter.doFilter(post, response, (req, res) -> {
            req.setAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE, "/api/v1/subjects/{id}/erasure");
            ((MockHttpServletResponse) res).setStatus(202);
        });
        SpanData s = sent.getFirst();
        assertThat(s.getName()).isEqualTo("POST /api/v1/subjects/{id}/erasure");
        assertThat(s.getTraceId()).isNotEqualTo("a".repeat(32));    // a caller can't write into our traces
        assertThat(s.getAttributes().get(AttributeKey.longKey("http.response.status_code"))).isEqualTo(202L);

        filter.doFilter(new MockHttpServletRequest("GET", "/api/v1/subjects"), new MockHttpServletResponse(), (req, res) -> { });
        assertThat(sent).hasSize(1);
        assertThatThrownBy(() -> filter.doFilter(new MockHttpServletRequest("POST", "/x"), new MockHttpServletResponse(),
                (req, res) -> {
                    throw new java.io.IOException("broken pipe");
                })).isInstanceOf(java.io.IOException.class);
    }
}
