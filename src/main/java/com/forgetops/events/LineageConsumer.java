package com.forgetops.events;

import com.forgetops.events.InboxRepository.Position;
import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.ConsumerRecords;
import org.apache.kafka.clients.consumer.OffsetAndMetadata;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.errors.WakeupException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.SmartLifecycle;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.List;
import java.util.Map;

/**
 * Day 17: reads the lineage topic. For every message: first the database transaction, then the Kafka offset.
 * A crash in between means the message comes again, which the inbox notices. The other order would lose it.
 */
@Component
@ConditionalOnBooleanProperty("forgetops.events.enabled")
@ConditionalOnProperty(name = "forgetops.events.transport", havingValue = "kafka", matchIfMissing = true)
public class LineageConsumer implements SmartLifecycle {

    private static final Logger log = LoggerFactory.getLogger(LineageConsumer.class);
    private static final Duration POLL = Duration.ofMillis(500);

    private final KafkaClients kafka;
    private final LineageInbox inbox;
    private volatile boolean running;
    private volatile Consumer<String, String> consumer;
    private Thread thread;

    public LineageConsumer(KafkaClients kafka, LineageInbox inbox) {
        this.kafka = kafka;
        this.inbox = inbox;
    }

    @Override
    public void start() {
        running = true;
        thread = Thread.ofVirtual().name("lineage-consumer").start(this::run);
    }

    private void run() {
        while (running) {
            try (Consumer<String, String> c = kafka.consumer()) {
                consumer = c;
                kafka.ensureTopic();
                c.subscribe(List.of(kafka.topic()));
                while (running) {
                    handle(c, c.poll(POLL));
                }
            } catch (WakeupException stopping) {
                return;
            } catch (RuntimeException e) {
                log.warn("The lineage consumer stumbled ({}); starting again in 3 s", e.getClass().getSimpleName());
                pause(3_000);
            }
        }
    }

    /** One partition at a time, in order; after a failure go back to exactly that message. */
    void handle(Consumer<String, String> c, ConsumerRecords<String, String> records) {
        for (TopicPartition p : records.partitions()) {
            for (ConsumerRecord<String, String> r : records.records(p)) {
                try {
                    inbox.receive(r.value(), new Position(r.topic(), r.partition(), r.offset()));
                } catch (RuntimeException e) {
                    log.warn("Message {}@{} could not be stored ({}); trying again", p, r.offset(), e.getClass().getSimpleName());
                    c.seek(p, r.offset());
                    pause(1_000);
                    break;
                }
                c.commitSync(Map.of(p, new OffsetAndMetadata(r.offset() + 1)));
            }
        }
    }

    private void pause(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            running = false;
        }
    }

    @Override
    public void stop() {
        running = false;
        Consumer<String, String> c = consumer;
        if (c != null) {
            c.wakeup();
        }
        try {
            if (thread != null) {
                thread.join(3_000);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    @Override
    public boolean isRunning() {
        return running;
    }
}
