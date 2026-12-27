package com.forgetops.telemetry;

import io.temporal.api.common.v1.Payload;
import io.temporal.common.context.ContextPropagator;
import io.temporal.common.converter.GlobalDataConverter;

import java.util.Map;

/**
 * Day 18: one erasure, one trace, even though it runs for days, on many threads, and through crashes. The trace
 * id travels in the header of the workflow, so it is part of Temporal's history: a worker that picks up the work
 * after a crash continues the same trace.
 */
public class TracePropagator implements ContextPropagator {

    private static final String HEADER = "traceparent";

    @Override
    public String getName() {
        return HEADER;
    }

    @Override
    public Object getCurrentContext() {
        return Spans.traceparent();
    }

    @Override
    public void setCurrentContext(Object traceparent) {
        Spans.inherit((String) traceparent);
    }

    @Override
    public Map<String, Payload> serializeContext(Object traceparent) {
        return traceparent == null ? Map.of()
                : Map.of(HEADER, GlobalDataConverter.get().toPayload(traceparent).orElseThrow());
    }

    @Override
    public Object deserializeContext(Map<String, Payload> header) {
        Payload p = header.get(HEADER);
        return p == null ? null : GlobalDataConverter.get().fromPayload(p, String.class, String.class);
    }
}
