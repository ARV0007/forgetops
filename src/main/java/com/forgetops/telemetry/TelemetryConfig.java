package com.forgetops.telemetry;

import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.exporter.otlp.http.trace.OtlpHttpSpanExporter;
import io.opentelemetry.sdk.resources.Resource;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.SpanLimits;
import io.opentelemetry.sdk.trace.export.BatchSpanProcessor;
import io.opentelemetry.sdk.trace.export.SpanExporter;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Duration;

/**
 * Day 18: OpenTelemetry, sending to Jaeger (or any OTLP collector). Spans go out in the background, in batches;
 * if the collector is down they are dropped, and the erasure doesn't notice.
 */
@Configuration
@ConditionalOnProperty("forgetops.telemetry.enabled")
public class TelemetryConfig {

    private static final Logger log = LoggerFactory.getLogger(TelemetryConfig.class);

    @Bean
    PrivacyGuard privacyGuard(@Value("${forgetops.telemetry.otlp-endpoint}") String endpoint) {
        SpanExporter otlp = OtlpHttpSpanExporter.builder().setEndpoint(endpoint).setTimeout(Duration.ofSeconds(5)).build();
        return new PrivacyGuard(otlp);
    }

    /** close() on shutdown sends what is still waiting. */
    @Bean(destroyMethod = "close")
    SdkTracerProvider tracerProvider(PrivacyGuard guard, @Value("${forgetops.chaos.chatty-traces:false}") boolean chatty) {
        SdkTracerProvider provider = provider(BatchSpanProcessor.builder(guard)
                .setScheduleDelay(Duration.ofSeconds(1)).setMaxQueueSize(8192).build());
        Spans.use(provider.get("forgetops"), chatty);
        if (chatty) {
            log.warn("CHAOS TEST ARMED: every prompt is written into its trace; the PrivacyGuard has to stop it");
        }
        return provider;
    }

    /** No host name, process id or command line in the resource: only which service this is. */
    static SdkTracerProvider provider(io.opentelemetry.sdk.trace.SpanProcessor processor) {
        return SdkTracerProvider.builder()
                .setResource(Resource.create(Attributes.of(AttributeKey.stringKey("service.name"), "forgetops")))
                .setSpanLimits(SpanLimits.builder().setMaxAttributeValueLength(200).setMaxNumberOfAttributes(32).build())
                .addSpanProcessor(processor).build();
    }
}
