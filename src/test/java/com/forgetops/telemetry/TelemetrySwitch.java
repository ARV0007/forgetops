package com.forgetops.telemetry;

import io.opentelemetry.api.OpenTelemetry;
import io.opentelemetry.sdk.common.CompletableResultCode;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.data.SpanData;
import io.opentelemetry.sdk.trace.export.SimpleSpanProcessor;
import io.opentelemetry.sdk.trace.export.SpanExporter;

import java.util.Collection;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/** Turns tracing on for one test, through the real PrivacyGuard, and collects what would be sent. */
public final class TelemetrySwitch implements AutoCloseable {

    public final List<SpanData> sent = new CopyOnWriteArrayList<>();
    private final SdkTracerProvider provider = TelemetryConfig.provider(SimpleSpanProcessor.create(new PrivacyGuard(new SpanExporter() {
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
    })));

    public TelemetrySwitch() {
        Spans.use(provider.get("test"), false);
    }

    @Override
    public void close() {
        Spans.use(OpenTelemetry.noop().getTracer("off"), false);
        Spans.inherit(null);
        provider.close();
    }
}
