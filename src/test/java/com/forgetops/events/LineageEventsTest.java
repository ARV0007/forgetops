package com.forgetops.events;

import com.forgetops.company.InProcessForgetOpsClient;
import com.forgetops.company.OutboxRelay;
import com.forgetops.company.OutboxRepository;
import com.forgetops.company.ReturnsConnector;
import com.forgetops.company.ReturnsDesk;
import com.forgetops.company.ReturnsRepository;
import com.forgetops.events.InboxRepository.Position;
import com.forgetops.events.LineageEvent.Type;
import com.forgetops.events.LineageInbox.Outcome;
import com.forgetops.keyvault.InMemoryKeyVault;
import com.forgetops.lineage.LineageModel.PassportStatus;
import com.forgetops.lineage.LineageService;
import com.forgetops.subject.SubjectService;
import com.forgetops.testsupport.Fakes.FakePassportRepository;
import com.forgetops.testsupport.Fakes.FakeStoreRepository;
import com.forgetops.testsupport.Fakes.FakeSubjectRepository;
import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.ConsumerRecords;
import org.apache.kafka.clients.consumer.MockConsumer;
import org.apache.kafka.clients.consumer.OffsetAndMetadata;
import org.apache.kafka.clients.consumer.OffsetResetStrategy;
import org.apache.kafka.clients.producer.MockProducer;
import org.apache.kafka.clients.producer.Producer;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.Node;
import org.apache.kafka.common.PartitionInfo;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.serialization.StringSerializer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionOperations;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Day 17: outbox -> Kafka -> inbox. Delivered at least once, applied exactly once, and never lost silently. */
class LineageEventsTest {

    private static final String TOPIC = "t";
    private static final TopicPartition P0 = new TopicPartition(TOPIC, 0);

    private final FakeInbox inboxRepo = new FakeInbox();
    private final FakeOutbox outbox = new FakeOutbox();
    private final FakeReturns returns = new FakeReturns();
    private final MockProducer<String, String> producer = new MockProducer<>(true, new StringSerializer(), new StringSerializer());
    private final MockConsumer<String, String> consumer = new MockConsumer<>(OffsetResetStrategy.EARLIEST);
    /** Rolls the fakes back when the work throws, like the database does. */
    private final TransactionOperations tx = new TransactionOperations() {
        @Override
        public <T> T execute(TransactionCallback<T> work) {
            Set<UUID> claimed = new HashSet<>(inboxRepo.claimed);
            List<OutboxRepository.Entry> waiting = new ArrayList<>(outbox.unsent);
            Map<UUID, ReturnsRepository.ReturnRequest> rows = new LinkedHashMap<>(returns.rows);
            try {
                return work.doInTransaction(new SimpleTransactionStatus());
            } catch (RuntimeException e) {
                inboxRepo.claimed = claimed;
                outbox.unsent = waiting;
                returns.rows = rows;
                throw e;
            }
        }
    };
    private final EventsProperties props = new EventsProperties(true, "nowhere:1", TOPIC, "g", "PLAINTEXT", "", "", "kafka");
    private final KafkaClients kafka = new KafkaClients(props) {
        @Override
        public Producer<String, String> producer() {
            return producer;
        }

        @Override
        public Consumer<String, String> consumer() {
            return new Probe();
        }

        @Override
        public void ensureTopic() {
        }
    };
    private LineageService lineage;
    private SubjectService subjects;
    private LineageInbox inbox;
    private ReturnsDesk desk;
    private UUID priya;

    @BeforeEach
    void setUp() {
        FakeSubjectRepository subjectRepo = new FakeSubjectRepository();
        FakeStoreRepository stores = new FakeStoreRepository();
        lineage = new LineageService(new FakePassportRepository(stores), stores, subjectRepo);
        subjects = new SubjectService(subjectRepo, new InMemoryKeyVault(), lineage);
        inbox = new LineageInbox(inboxRepo, lineage, subjects, tx);
        var client = new InProcessForgetOpsClient(subjectRepo, subjects, lineage);
        desk = new ReturnsDesk(returns, outbox, client, tx);
        priya = client.ensureSubject("cust-priya");
    }

    // ---------------------------------------------------------------- the sender

    @Test
    void aRowAndItsAnnouncementExistTogetherOrNotAtAll() {
        desk.open("cust-priya", "7731", "Wrong size", "14 MG Road, Indore");
        assertThat(returns.rows).hasSize(1);
        assertThat(outbox.unsent).hasSize(1);

        outbox.broken = true;
        assertThatThrownBy(() -> desk.open("cust-priya", "7732", "Too small", "14 MG Road, Indore")).isInstanceOf(DataAccessResourceFailureException.class);
        assertThat(returns.rows).hasSize(1);                        // the row went back too
    }

    @Test
    void announcementsHoldIdsOnlyAndStayInOrderPerPerson() {
        UUID id = desk.open("cust-priya", "7731", "Wrong size, call +91 98765 43210", "14 MG Road, Indore");
        desk.close(id);
        relay(false).flush();

        List<ProducerRecord<String, String>> sent = producer.history();
        assertThat(sent).hasSize(2).allMatch(r -> r.key().equals(priya.toString()));       // one key = one partition = in order
        assertThat(sent).extracting(r -> LineageEvent.parse(r.value()).type()).containsExactly(Type.COPY_CREATED, Type.COPY_DELETED);
        assertThat(sent.toString()).doesNotContain("cust-priya", "98765", "MG Road", "Wrong size", "7731");
        assertThat(outbox.pending()).isZero();
    }

    @Test
    void aRelayThatDiesAfterSendingSendsAgainAndTheReceiverNotices() {
        desk.open("cust-priya", "7731", "Wrong size", "14 MG Road, Indore");
        OutboxRelay relay = relay(true);
        assertThatThrownBy(relay::flush).hasMessageContaining("died");
        assertThat(outbox.pending()).isEqualTo(1);                  // it doesn't know that it was sent
        relay.flush();
        assertThat(producer.history()).hasSize(2);

        assertThat(receive(0, producer.history().get(0).value())).isEqualTo(Outcome.APPLIED);
        assertThat(receive(1, producer.history().get(1).value())).isEqualTo(Outcome.DUPLICATE);
        assertThat(lineage.liveCopies(priya, ReturnsDesk.STORE)).hasSize(1);
    }

    @Test
    void anUnconfirmedMessageStaysInTheOutbox() {
        desk.open("cust-priya", "7731", "Wrong size", "14 MG Road, Indore");
        MockProducer<String, String> dead = new MockProducer<>(false, new StringSerializer(), new StringSerializer()) {
            @Override
            public synchronized void flush() {
                errorNext(new org.apache.kafka.common.errors.TimeoutException("no broker"));
            }
        };
        OutboxRelay relay = new OutboxRelay(outbox, new KafkaClients(props) {
            @Override
            public Producer<String, String> producer() {
                return dead;
            }

            @Override
            public void ensureTopic() {
            }
        }, tx, props, inbox, false);
        assertThatThrownBy(relay::flush).hasMessageContaining("did not confirm");
        assertThat(outbox.pending()).isEqualTo(1);
    }

    // ---------------------------------------------------------------- the receiver

    @Test
    void ifTheDatabaseFailsHalfwayNothingIsRememberedAndTheNextDeliveryWorks() {
        String message = created("return:" + UUID.randomUUID()).toJson();
        LineageService failing = new LineageService(new FakePassportRepository(new FakeStoreRepository()), new FakeStoreRepository(), null) {
            @Override
            public com.forgetops.lineage.LineageViews.CopyOccupants occupants(String store, String locator) {
                throw new DataAccessResourceFailureException("connection lost");
            }
        };
        LineageInbox halfway = new LineageInbox(inboxRepo, failing, subjects, tx);
        assertThatThrownBy(() -> halfway.receive(message, at(0))).isInstanceOf(DataAccessResourceFailureException.class);
        assertThat(inboxRepo.claimed).isEmpty();                    // otherwise the retry would be taken for a duplicate
        assertThat(inboxRepo.dead).isEmpty();
        assertThat(receive(0, message)).isEqualTo(Outcome.APPLIED);
    }

    @Test
    void theConsumerGoesBackToAMessageItCouldNotStoreAndNeverSkipsIt() {
        String first = created("return:a").toJson();
        String second = created("return:b").toJson();
        int[] failures = {1};
        LineageInbox flaky = new LineageInbox(inboxRepo, lineage, subjects, tx) {
            @Override
            public Outcome receive(String message, Position at) {
                if (at.offset() == 1 && failures[0]-- > 0) {
                    throw new DataAccessResourceFailureException("connection lost");
                }
                return super.receive(message, at);
            }
        };
        consumer.assign(List.of(P0));
        consumer.updateBeginningOffsets(Map.of(P0, 0L));
        consumer.seek(P0, 2);
        LineageConsumer c = new LineageConsumer(kafka, flaky);
        c.handle(consumer, records(first, second));
        assertThat(consumer.position(P0)).isEqualTo(1);             // back to the one that failed
        assertThat(consumer.committed(Set.of(P0)).get(P0).offset()).isEqualTo(1);
        c.handle(consumer, records(first, second));
        assertThat(consumer.committed(Set.of(P0)).get(P0).offset()).isEqualTo(2);
        assertThat(lineage.liveCopies(priya, ReturnsDesk.STORE)).hasSize(2);
    }

    @Test
    void messagesThatCanNeverWorkArePutAsideWithoutTheirContent() {
        String good = created("return:x").toJson();
        List<String> junk = List.of("", "hello", "[]", "{}", good.replace("\"v\":1", "\"v\":2"), good.replace("COPY_CREATED", "DROP_TABLE"),
                good.replace(ReturnsDesk.STORE, "no.such.store"), good.replace(priya.toString(), UUID.randomUUID().toString()),
                "Priya's phone is +91 98765 43210", good.replace("return:x", "x".repeat(501)));
        for (int i = 0; i < junk.size(); i++) {
            assertThat(receive(i, junk.get(i))).as(junk.get(i)).isEqualTo(Outcome.REJECTED);
        }
        assertThat(receive(99, null)).isEqualTo(Outcome.REJECTED);
        assertThat(inboxRepo.dead).hasSize(junk.size() + 1);
        assertThat(inboxRepo.dead.values().toString()).doesNotContain("98765", "Priya");
        assertThat(receive(100, good)).isEqualTo(Outcome.APPLIED);  // and the queue moves on
    }

    @Test
    void createdThenDeletedEndsErasedAndTheCartographerMayBeFirst() {
        LineageEvent e = created("return:1");
        lineage.adopt(priya, ReturnsDesk.STORE, "return:1", "unknown");             // found before its event arrived
        assertThat(receive(0, e.toJson())).isEqualTo(Outcome.APPLIED);
        assertThat(lineage.occupants(ReturnsDesk.STORE, "return:1").subjects()).hasSize(1);
        receive(1, new LineageEvent(UUID.randomUUID(), Type.COPY_DELETED, priya, ReturnsDesk.STORE, "return:1", "delivery").toJson());
        assertThat(lineage.occupants(ReturnsDesk.STORE, "return:1").subjects()).allMatch(o -> o.status() == PassportStatus.ERASED);
        receive(2, e.toJson());                                                      // an old "created", replayed
        assertThat(lineage.liveCopies(priya, ReturnsDesk.STORE)).isEmpty();
    }

    @Test
    void aCopyMadeAfterSheWasForgottenIsRecordedAndMarkedLate() {
        subjects.shred(priya);
        assertThat(receive(0, created("return:new").toJson())).isEqualTo(Outcome.APPLIED);
        assertThat(lineage.liveCopies(priya, ReturnsDesk.STORE)).hasSize(1);        // the truth: it exists
        assertThat(inboxRepo.late).isEqualTo(1);
    }

    // ---------------------------------------------------------------- erasing with events on their way

    @Test
    void anErasureWaitsUntilEveryAnnouncedCopyIsKnown() {
        List<String> order = new ArrayList<>();
        EventSource source = source(() -> order.add("flushed"));
        LineageCatchUp catchUp = new LineageCatchUp(props, kafka, List.of(source), inboxRepo);
        theLogEndsAt(5);
        assertThatThrownBy(() -> catchUp.await(Duration.ofMillis(300))).hasMessageContaining("5 message(s)");
        consumerIsAt(3);
        assertThat(catchUp.lag()).isEqualTo(2);
        consumerIsAt(5);
        catchUp.await(Duration.ofMillis(300));
        assertThat(order).hasSize(2);                               // each time, the company sends what's waiting first
    }

    @Test
    void theStepStopsForKafkaBeingDownAndForAMessageAboutHerNobodyCouldApply() {
        CatchUpStep down = new CatchUpStep(new LineageCatchUp(props, kafka, List.of(source(() -> {
            throw new IllegalStateException("Kafka did not confirm an announcement");
        })), inboxRepo));
        assertThatThrownBy(() -> down.erase(priya)).hasMessageContaining("did not confirm");

        theLogEndsAt(0);
        CatchUpStep step = new CatchUpStep(new LineageCatchUp(props, kafka, List.of(), inboxRepo));
        assertThat(step.erase(priya).detail()).contains("known");
        receive(0, created("return:x").toJson().replace(ReturnsDesk.STORE, "no.such.store"));
        assertThatThrownBy(() -> step.erase(priya)).hasMessageContaining("may be about her");
        assertThat(inboxRepo.resolve(inboxRepo.dead.values().iterator().next().id(), "ops-admin")).isTrue();
        assertThat(step.erase(priya).detail()).contains("known");
        assertThat(new CatchUpStep(LineageCatchUp.off()).hasWork(priya, Map.of())).isFalse();
    }

    // ---------------------------------------------------------------- Day 22: one server, no Kafka

    @Test
    void withoutKafkaTheOutboxHandsOverDirectlyAndEveryRuleStillHolds() {
        EventsProperties direct = new EventsProperties(true, "", TOPIC, "g", "PLAINTEXT", "", "", "direct");
        OutboxRelay relay = new OutboxRelay(outbox, null, tx, direct, inbox, false);
        CatchUpStep step = new CatchUpStep(new LineageCatchUp(direct, null, List.of(relay), inboxRepo));
        desk.open("cust-priya", "7731", "Wrong size", "14 MG Road, Indore");
        List<OutboxRepository.Entry> announced = new ArrayList<>(outbox.unsent);

        assertThat(step.hasWork(priya, Map.of())).isTrue();
        step.erase(priya);                                          // catches up by itself, nobody else has to run
        assertThat(lineage.liveCopies(priya, ReturnsDesk.STORE)).hasSize(1);
        assertThat(outbox.pending()).isZero();

        outbox.unsent.addAll(announced);                            // it died before writing "sent": the same again
        relay.flush();
        assertThat(lineage.liveCopies(priya, ReturnsDesk.STORE)).hasSize(1);

        outbox.add(UUID.randomUUID(), priya.toString(), created("return:x").toJson().replace(ReturnsDesk.STORE, "no.such.store"));
        desk.open("cust-priya", "7740", "Too small", "14 MG Road, Indore");
        relay.flush();                                              // one bad message doesn't hold up the next
        assertThat(lineage.liveCopies(priya, ReturnsDesk.STORE)).hasSize(2);
        assertThatThrownBy(() -> step.erase(priya)).hasMessageContaining("may be about her");
    }

    @Test
    void switchedOffWithAnnouncementsWaitingMeansNoErasure() {
        EventsProperties off = new EventsProperties(false, "", TOPIC, "g", "PLAINTEXT", "", "", "kafka");
        OutboxRelay relay = new OutboxRelay(outbox, null, tx, off, inbox, false);
        CatchUpStep step = new CatchUpStep(new LineageCatchUp(off, null, List.of(relay), inboxRepo));
        assertThat(step.hasWork(priya, Map.of())).isFalse();
        desk.open("cust-priya", "7731", "Wrong size", "14 MG Road, Indore");
        assertThat(step.hasWork(priya, Map.of())).isTrue();
        assertThatThrownBy(() -> step.erase(priya)).hasMessageContaining("still in the outbox");
    }

    @Test
    void theReturnsDeskCutsHerOutOfSomeoneElsesRequest() {
        UUID id = desk.open("cust-rahul", "6610", "Gift from Priya Sharma, wrong colour", "7 Park Street");
        new ReturnsConnector(returns).redact(List.of("return:" + id), List.of("Priya Sharma"));
        assertThat(returns.rows.get(id).reason()).doesNotContain("Priya").contains("wrong colour");
    }

    // ---------------------------------------------------------------- helpers

    private LineageEvent created(String locator) {
        return new LineageEvent(UUID.randomUUID(), Type.COPY_CREATED, priya, ReturnsDesk.STORE, locator, "delivery");
    }

    private Outcome receive(long offset, String message) {
        return inbox.receive(message, at(offset));
    }

    private static Position at(long offset) {
        return new Position(TOPIC, 0, offset);
    }

    private OutboxRelay relay(boolean chaos) {
        return new OutboxRelay(outbox, kafka, tx, props, inbox, chaos);
    }

    private static EventSource source(Runnable flush) {
        return new EventSource() {
            @Override
            public void flush() {
                flush.run();
            }

            @Override
            public long pending() {
                return 0;
            }
        };
    }

    private long committed = -1;
    private long end;

    private void theLogEndsAt(long offset) {
        end = offset;
    }

    private void consumerIsAt(long offset) {
        committed = offset;
    }

    private final class Probe extends MockConsumer<String, String> {
        Probe() {
            super(OffsetResetStrategy.EARLIEST);
        }

        @Override
        public synchronized List<PartitionInfo> partitionsFor(String topic) {
            return List.of(new PartitionInfo(topic, 0, Node.noNode(), new Node[0], new Node[0]));
        }

        @Override
        public synchronized Map<TopicPartition, Long> endOffsets(Collection<TopicPartition> p) {
            return Map.of(P0, end);
        }

        @Override
        public synchronized Map<TopicPartition, Long> beginningOffsets(Collection<TopicPartition> p) {
            return Map.of(P0, 0L);
        }

        @Override
        public synchronized Map<TopicPartition, OffsetAndMetadata> committed(Set<TopicPartition> p) {
            return committed < 0 ? Map.of() : Map.of(P0, new OffsetAndMetadata(committed));
        }
    }

    private static ConsumerRecords<String, String> records(String... values) {
        List<ConsumerRecord<String, String>> out = new ArrayList<>();
        for (int i = 0; i < values.length; i++) {
            out.add(new ConsumerRecord<>(TOPIC, 0, i, "k", values[i]));
        }
        return new ConsumerRecords<>(Map.of(P0, out));
    }

    static class FakeInbox extends InboxRepository {
        Set<UUID> claimed = new HashSet<>();
        final Map<Position, DeadLetter> dead = new LinkedHashMap<>();
        long late;

        FakeInbox() {
            super(null);
        }

        @Override
        public boolean claim(LineageEvent e, Position at, boolean isLate) {
            boolean first = claimed.add(e.eventId());
            late += first && isLate ? 1 : 0;
            return first;
        }

        @Override
        public void bury(Position at, UUID subjectId, String reason) {
            dead.putIfAbsent(at, new DeadLetter(UUID.randomUUID(), subjectId, reason, at.partition(), at.offset(), "now", null));
        }

        @Override
        public long unresolvedFor(UUID subjectId) {
            return dead.values().stream().filter(d -> d.resolvedBy() == null)
                    .filter(d -> d.subjectId() == null || d.subjectId().equals(subjectId)).count();
        }

        @Override
        public boolean resolve(UUID id, String by) {
            dead.replaceAll((at, d) -> d.id().equals(id) ? new DeadLetter(id, d.subjectId(), d.reason(), d.partition(), d.offset(), d.receivedAt(), by) : d);
            return true;
        }
    }

    static class FakeOutbox extends OutboxRepository {
        List<Entry> unsent = new ArrayList<>();
        boolean broken;
        long next = 1;

        FakeOutbox() {
            super(null);
        }

        @Override
        public void add(UUID eventId, String key, String payload) {
            if (broken) {
                throw new DataAccessResourceFailureException("disk full");
            }
            unsent.add(new Entry(next++, key, payload));
        }

        @Override
        public void lock() {
        }

        @Override
        public List<Entry> unsent(int max) {
            return unsent.stream().limit(max).toList();
        }

        @Override
        public void markSent(Collection<Long> ids) {
            unsent.removeIf(e -> ids.contains(e.id()));
        }

        @Override
        public long pending() {
            return unsent.size();
        }
    }

    static class FakeReturns extends ReturnsRepository {
        Map<UUID, ReturnRequest> rows = new LinkedHashMap<>();

        FakeReturns() {
            super(null);
        }

        @Override
        public void insert(ReturnRequest r) {
            rows.put(r.id(), r);
        }

        @Override
        public List<ReturnRequest> all() {
            return List.copyOf(rows.values());
        }

        @Override
        public void update(ReturnRequest r) {
            rows.put(r.id(), r);
        }

        @Override
        public int delete(Collection<UUID> ids) {
            int before = rows.size();
            rows.keySet().removeAll(ids);
            return before - rows.size();
        }
    }
}
