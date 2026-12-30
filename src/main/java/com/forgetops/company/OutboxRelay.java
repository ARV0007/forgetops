package com.forgetops.company;

import com.forgetops.events.EventSource;
import com.forgetops.events.EventsProperties;
import com.forgetops.events.InboxRepository.Position;
import com.forgetops.events.KafkaClients;
import com.forgetops.events.LineageInbox;
import com.forgetops.company.OutboxRepository.Entry;
import org.apache.kafka.clients.producer.Producer;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.clients.producer.RecordMetadata;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.SmartLifecycle;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionOperations;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Day 17: carries the outbox to Kafka. Send, wait until Kafka confirms, then mark as sent. If it dies between
 * the last two, the next run sends the same announcements again: at least once, never "maybe". The receiver
 * recognises repeats by the event id.
 *
 * The chaos switch FORGETOPS_CHAOS_RELAY_CRASH plays exactly that death, once.
 */
@Component
public class OutboxRelay implements EventSource, SmartLifecycle {

    private static final Logger log = LoggerFactory.getLogger(OutboxRelay.class);
    private static final int BATCH = 100;

    private final OutboxRepository outbox;
    private final KafkaClients kafka;
    private final TransactionOperations tx;
    private final EventsProperties props;
    private final LineageInbox inbox;
    private final AtomicBoolean dieBeforeMarking;
    private volatile boolean running;
    private Producer<String, String> producer;
    private Thread thread;

    public OutboxRelay(OutboxRepository outbox, KafkaClients kafka, TransactionOperations tx, EventsProperties props, LineageInbox inbox,
                       @Value("${forgetops.chaos.relay-crash:false}") boolean relayCrash) {
        this.outbox = outbox;
        this.kafka = kafka;
        this.tx = tx;
        this.props = props;
        this.inbox = inbox;
        this.dieBeforeMarking = new AtomicBoolean(relayCrash);
        if (relayCrash) {
            log.warn("CHAOS TEST ARMED: the outbox relay will fail once after sending, before writing that down");
        }
    }

    @Override
    public long pending() {
        return outbox.pending();
    }

    @Override
    public void flush() {
        while (sendBatch() == BATCH) {
            // more waiting
        }
    }

    private int sendBatch() {
        return props.direct() ? handOver() : sendToKafka();
    }

    /**
     * Day 22: without Kafka. Each announcement is applied in its own transaction (one bad one must not undo the
     * others) and only then marked. If we die in between, it comes again, and the inbox knows its id.
     */
    private synchronized int handOver() {
        List<Entry> batch = outbox.unsent(BATCH);
        for (Entry e : batch) {
            inbox.receive(e.payload(), new Position("direct", 0, e.id()));
            outbox.markSent(List.of(e.id()));
        }
        return batch.size();
    }

    private int sendToKafka() {
        Integer sent = tx.execute(status -> {
            outbox.lock();
            List<Entry> batch = outbox.unsent(BATCH);
            if (batch.isEmpty()) {
                return 0;
            }
            Producer<String, String> p = producer();
            List<Future<RecordMetadata>> confirmations = new ArrayList<>();
            batch.forEach(e -> confirmations.add(p.send(new ProducerRecord<>(kafka.topic(), e.key(), e.payload()))));
            p.flush();
            confirmations.forEach(OutboxRelay::confirmed);
            if (dieBeforeMarking.compareAndSet(true, false)) {
                log.warn("CHAOS: {} announcement(s) sent, but the relay dies before writing that down", batch.size());
                throw new IllegalStateException("chaos: relay died");
            }
            outbox.markSent(batch.stream().map(Entry::id).toList());
            return batch.size();
        });
        return sent == null ? 0 : sent;
    }

    private static void confirmed(Future<RecordMetadata> f) {
        try {
            f.get();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while sending");
        } catch (ExecutionException e) {
            throw new IllegalStateException("Kafka did not confirm an announcement: " + e.getCause().getClass().getSimpleName());
        }
    }

    /** Made on first use, so the shop starts (and works) without Kafka. */
    private synchronized Producer<String, String> producer() {
        if (producer == null) {
            kafka.ensureTopic();
            producer = kafka.producer();
        }
        return producer;
    }

    @Override
    public void start() {
        if (!props.enabled()) {
            return;
        }
        running = true;
        thread = Thread.ofVirtual().name("outbox-relay").start(() -> {
            boolean quiet = false;
            while (running) {
                try {
                    flush();
                    quiet = false;
                    Thread.sleep(500);
                } catch (InterruptedException e) {
                    return;
                } catch (RuntimeException e) {
                    if (!quiet) {                               // once per outage, not every few seconds
                        log.warn("Announcements stay in the outbox for now: {}", e.getMessage());
                        quiet = true;
                    }
                    try {
                        Thread.sleep(2_000);
                    } catch (InterruptedException stop) {
                        return;
                    }
                }
            }
        });
    }

    @Override
    public void stop() {
        running = false;
        if (thread != null) {
            thread.interrupt();
        }
        synchronized (this) {
            if (producer != null) {
                producer.close(java.time.Duration.ofSeconds(2));
                producer = null;
            }
        }
    }

    @Override
    public boolean isRunning() {
        return running;
    }
}
