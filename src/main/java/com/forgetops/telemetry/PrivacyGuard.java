package com.forgetops.telemetry;

import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.api.common.AttributesBuilder;
import io.opentelemetry.sdk.common.CompletableResultCode;
import io.opentelemetry.sdk.trace.data.DelegatingSpanData;
import io.opentelemetry.sdk.trace.data.EventData;
import io.opentelemetry.sdk.trace.data.LinkData;
import io.opentelemetry.sdk.trace.data.SpanData;
import io.opentelemetry.sdk.trace.data.StatusData;
import io.opentelemetry.sdk.trace.export.SpanExporter;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Pattern;

/**
 * Day 18: the last door before a trace leaves the app. A trace store is a copy like any other, and it is a bad
 * one: nobody can delete one person from it. So nothing personal may get in.
 *
 * It keeps what is known to be harmless and drops the rest (an allowlist). The other way round, searching for
 * phone numbers and names to remove, misses the first detail nobody thought of.
 *
 *   attributes      only those in Attr, and only values that fit
 *   names           only words we use ourselves
 *   events, errors  gone (they carry exception messages and stack traces)
 */
public class PrivacyGuard implements SpanExporter {

    private static final Logger log = LoggerFactory.getLogger(PrivacyGuard.class);
    /** Exactly the names we use. "Letters only" would not do: "chat about Priya Sharma" is letters only. */
    private static final Pattern NAME = Pattern.compile("request|plan|attack|verify|score|notarize|recheck retention"
            + "|chat|embeddings|wait for approval|wait for a human"
            + "|agent (cartographer|tracer|adversary|counsel)|ask [a-z]+-[a-z]+|step [A-Z_]{1,40}"
            + "|(POST|PUT|PATCH|DELETE) /[a-z0-9/{}._-]{0,120}");

    private final SpanExporter next;
    private final AtomicLong dropped = new AtomicLong();
    private final AtomicBoolean told = new AtomicBoolean();

    public PrivacyGuard(SpanExporter next) {
        this.next = next;
    }

    @Override
    public CompletableResultCode export(Collection<SpanData> spans) {
        List<SpanData> clean = new ArrayList<>(spans.size());
        long before = dropped.get();
        spans.forEach(s -> clean.add(new Clean(s, dropped)));
        if (dropped.get() > before && told.compareAndSet(false, true)) {
            log.warn("Something tried to write fields into a trace that are not on the list (see telemetry/Attr). "
                    + "They were dropped. Told once; {} so far", dropped.get());
        }
        return next.export(clean);
    }

    public long dropped() {
        return dropped.get();
    }

    @Override
    public CompletableResultCode flush() {
        return next.flush();
    }

    @Override
    public CompletableResultCode shutdown() {
        return next.shutdown();
    }

    static boolean nameAllowed(String name) {
        return NAME.matcher(name).matches();
    }

    /** Decided once, when the span leaves; the original is never handed on. */
    private static final class Clean extends DelegatingSpanData {

        private final String name;
        private final Attributes attributes;
        private final StatusData status;
        private final List<LinkData> links;

        Clean(SpanData s, AtomicLong dropped) {
            super(s);
            this.name = nameAllowed(s.getName()) ? s.getName() : "(name removed)";
            AttributesBuilder kept = Attributes.builder();
            long[] lost = {name.equals(s.getName()) ? 0 : 1};
            s.getAttributes().forEach((key, value) -> {
                if (Attr.allowed(key.getKey(), value)) {
                    @SuppressWarnings("unchecked")
                    AttributeKey<Object> k = (AttributeKey<Object>) key;
                    kept.put(k, value);
                } else {
                    lost[0]++;
                }
            });
            this.attributes = kept.build();
            this.status = StatusData.create(s.getStatus().getStatusCode(), "");
            this.links = s.getLinks().stream().map(l -> LinkData.create(l.getSpanContext())).toList();
            dropped.addAndGet(lost[0] + s.getEvents().size() + (s.getStatus().getDescription().isEmpty() ? 0 : 1));
        }

        @Override
        public String getName() {
            return name;
        }

        @Override
        public Attributes getAttributes() {
            return attributes;
        }

        @Override
        public int getTotalAttributeCount() {
            return attributes.size();
        }

        @Override
        public List<EventData> getEvents() {
            return List.of();
        }

        @Override
        public int getTotalRecordedEvents() {
            return 0;
        }

        @Override
        public StatusData getStatus() {
            return status;
        }

        @Override
        public List<LinkData> getLinks() {
            return links;
        }
    }
}
