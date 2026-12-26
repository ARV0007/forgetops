package com.forgetops.events;

import org.apache.kafka.clients.CommonClientConfigs;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.Producer;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.common.config.SaslConfigs;
import org.apache.kafka.common.errors.TopicExistsException;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.apache.kafka.common.serialization.StringSerializer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;

/** Day 17: the only place that knows how to talk to Kafka. */
@Component
public class KafkaClients {

    static final int PARTITIONS = 3;
    /** Events hold ids only, and ForgetOps keeps what it learned. The log itself needn't be kept long. */
    static final long RETENTION_MS = TimeUnit.DAYS.toMillis(7);
    private static final Logger log = LoggerFactory.getLogger(KafkaClients.class);

    private final EventsProperties props;

    public KafkaClients(EventsProperties props) {
        this.props = props;
    }

    /**
     * acks=all and idempotence: Kafka itself drops duplicates caused by the producer's own network retries.
     * It can't know about duplicates from OUR retries (a crash between "sent" and "marked as sent").
     */
    public Producer<String, String> producer() {
        Map<String, Object> c = common();
        c.put(ProducerConfig.ACKS_CONFIG, "all");
        c.put(ProducerConfig.ENABLE_IDEMPOTENCE_CONFIG, true);
        c.put(ProducerConfig.MAX_BLOCK_MS_CONFIG, 5_000);
        c.put(ProducerConfig.REQUEST_TIMEOUT_MS_CONFIG, 5_000);
        c.put(ProducerConfig.DELIVERY_TIMEOUT_MS_CONFIG, 10_000);
        return new KafkaProducer<>(c, new StringSerializer(), new StringSerializer());
    }

    /** Offsets are committed by hand, only after the database transaction. */
    public Consumer<String, String> consumer() {
        Map<String, Object> c = common();
        c.put(ConsumerConfig.GROUP_ID_CONFIG, props.group());
        c.put(ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG, false);
        c.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
        c.put(ConsumerConfig.ISOLATION_LEVEL_CONFIG, "read_committed");
        c.put(ConsumerConfig.MAX_POLL_RECORDS_CONFIG, 100);
        c.put(ConsumerConfig.SESSION_TIMEOUT_MS_CONFIG, 10_000);       // after a crash, take over within seconds
        c.put(ConsumerConfig.HEARTBEAT_INTERVAL_MS_CONFIG, 3_000);
        c.put(ConsumerConfig.DEFAULT_API_TIMEOUT_MS_CONFIG, 8_000);
        c.put(ConsumerConfig.REQUEST_TIMEOUT_MS_CONFIG, 7_000);
        return new KafkaConsumer<>(c, new StringDeserializer(), new StringDeserializer());
    }

    /** Create our topic if it isn't there. Where only an operator may do that, it must exist already. */
    public void ensureTopic() {
        Map<String, Object> c = common();
        c.put(CommonClientConfigs.DEFAULT_API_TIMEOUT_MS_CONFIG, 5_000);
        c.put(CommonClientConfigs.REQUEST_TIMEOUT_MS_CONFIG, 4_000);
        try (Admin admin = Admin.create(c)) {
            admin.createTopics(List.of(new NewTopic(props.topic(), PARTITIONS, (short) 1)
                    .configs(Map.of("retention.ms", String.valueOf(RETENTION_MS))))).all().get(6, TimeUnit.SECONDS);
            log.info("Kafka topic {} created", props.topic());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (ExecutionException e) {
            if (!(e.getCause() instanceof TopicExistsException)) {
                log.warn("Could not create the Kafka topic {}: {}", props.topic(), e.getCause().getClass().getSimpleName());
            }
        } catch (Exception e) {
            log.warn("Could not create the Kafka topic {}: {}", props.topic(), e.getClass().getSimpleName());
        }
    }

    public String topic() {
        return props.topic();
    }

    private Map<String, Object> common() {
        Map<String, Object> c = new HashMap<>();
        c.put(CommonClientConfigs.BOOTSTRAP_SERVERS_CONFIG, props.bootstrapServers());
        c.put(CommonClientConfigs.SECURITY_PROTOCOL_CONFIG, props.securityProtocol());
        if (props.securityProtocol().startsWith("SASL")) {
            c.put(SaslConfigs.SASL_MECHANISM, props.saslMechanism());
            c.put(SaslConfigs.SASL_JAAS_CONFIG, props.saslJaasConfig());
        }
        return c;
    }
}
