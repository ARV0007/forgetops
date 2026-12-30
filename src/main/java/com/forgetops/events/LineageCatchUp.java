package com.forgetops.events;

import com.forgetops.common.SharedRun;
import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.OffsetAndMetadata;
import org.apache.kafka.common.TopicPartition;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Day 17: "do we know every copy the company has announced so far?" With direct calls the answer was always
 * yes. With events, an announcement can still be on its way while an erasure is being planned, and that copy
 * would survive it. So before planning, and again before erasing: have the company send what's waiting, then
 * wait until the consumer has passed the end of the log as it is now.
 */
@Service
public class LineageCatchUp {

    private final EventsProperties props;
    private final KafkaClients kafka;
    private final List<EventSource> sources;
    private final InboxRepository inbox;
    private final SharedRun<Duration, Boolean> together = new SharedRun<>(1000, limits -> {
        catchUp(limits.stream().max(Comparator.naturalOrder()).orElseThrow());
        return Collections.nCopies(limits.size(), true);
    });

    public LineageCatchUp(EventsProperties props, KafkaClients kafka, List<EventSource> sources, InboxRepository inbox) {
        this.props = props;
        this.kafka = kafka;
        this.sources = sources;
        this.inbox = inbox;
    }

    /** For tests and setups without events. */
    public static LineageCatchUp off() {
        return new LineageCatchUp(new EventsProperties(false, "", "", "", "PLAINTEXT", "", "", "kafka"), null, List.of(), null);
    }

    public boolean enabled() {
        return props.enabled();
    }

    /** Throws if it doesn't get there in time: then nobody may claim to know every copy. */
    public void await(Duration atMost) {
        if (!enabled()) {
            nothingMayWait("and events are switched off, so nobody will ever read them");
            return;
        }
        if (props.direct()) {                                           // Day 22: no Kafka in between
            sources.forEach(EventSource::flush);
            nothingMayWait("although they were just handed over");
            return;
        }
        together.submit(atMost);
    }

    /** Day 22: a copy that was announced but not read is a copy that would survive the erasure. */
    private void nothingMayWait(String why) {
        long waiting = pending();
        if (waiting > 0) {
            throw new IllegalStateException(waiting + " announcement(s) are still in the outbox, " + why);
        }
    }

    /**
     * Day 20: one look at Kafka for everyone who is waiting. The end of the topic is read after the last of them
     * asked, so it covers what any of them needs. (A thousand erasures opened a thousand connections for this.)
     */
    private void catchUp(Duration atMost) {
        long deadline = System.nanoTime() + atMost.toNanos();
        sources.forEach(EventSource::flush);
        try (Consumer<String, String> probe = kafka.consumer()) {        // never subscribes: it only asks
            List<TopicPartition> partitions = probe.partitionsFor(kafka.topic()).stream()
                    .map(p -> new TopicPartition(p.topic(), p.partition())).toList();
            Map<TopicPartition, Long> end = probe.endOffsets(partitions);
            while (behind(probe, partitions, end) > 0) {
                if (System.nanoTime() > deadline) {
                    throw new IllegalStateException("Announced copies are still on their way (" + behind(probe, partitions, end) + " message(s) not read yet)");
                }
                Thread.sleep(200);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while waiting for announced copies");
        }
    }

    /** Messages between where the consumer group is and {@code end}. */
    private static long behind(Consumer<String, String> probe, List<TopicPartition> partitions, Map<TopicPartition, Long> end) {
        Map<TopicPartition, Long> begin = probe.beginningOffsets(partitions);
        Map<TopicPartition, OffsetAndMetadata> committed = probe.committed(new HashSet<>(partitions));
        long total = 0;
        for (TopicPartition p : partitions) {
            OffsetAndMetadata c = committed.get(p);
            total += Math.max(0, end.get(p) - Math.max(begin.get(p), c == null ? 0 : c.offset()));
        }
        return total;
    }

    public long lag() {
        if (props.direct()) {
            return pending();
        }
        try (Consumer<String, String> probe = kafka.consumer()) {
            List<TopicPartition> partitions = probe.partitionsFor(kafka.topic()).stream()
                    .map(p -> new TopicPartition(p.topic(), p.partition())).toList();
            return behind(probe, partitions, probe.endOffsets(partitions));
        }
    }

    public long pending() {
        return sources.stream().mapToLong(EventSource::pending).sum();
    }

    /** Messages nobody could apply, about her or about we don't know whom. */
    public long unresolvedFor(UUID subjectId) {
        return enabled() ? inbox.unresolvedFor(subjectId) : 0;
    }
}
