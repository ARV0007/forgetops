package com.forgetops.subject;

import com.forgetops.keyvault.InMemoryKeyVault;
import com.forgetops.subject.SubjectViews.RecordView;
import com.forgetops.subject.SubjectViews.ShredResult;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The whole Day 1 story in one test class: Priya and Rahul both share data,
 * Priya asks to be forgotten, and only Priya disappears.
 */
class CryptoShreddingFlowTest {

    private FakeRepository repository;
    private InMemoryKeyVault vault;
    private SubjectService service;

    @BeforeEach
    void setUp() {
        repository = new FakeRepository();
        vault = new InMemoryKeyVault();
        service = new SubjectService(repository, vault);
    }

    @Test
    void shreddingPriyaMakesAllHerRecordsUnreadable() {
        Subject priya = service.register("cust-priya");
        service.addRecord(priya.id(), "name", "Priya Sharma", "support");
        service.addRecord(priya.id(), "address", "12 MG Road, Indore", "delivery");

        ShredResult result = service.shred(priya.id());

        assertThat(result.keyStillExists()).isFalse();
        assertThat(result.recordsNowUnreadable()).isEqualTo(2);
        assertThat(service.readRecords(priya.id()))
                .allSatisfy(r -> {
                    assertThat(r.readable()).isFalse();
                    assertThat(r.value()).isNull();
                });
    }

    @Test
    void rahulIsUntouchedWhenPriyaIsShredded() {
        Subject priya = service.register("cust-priya");
        Subject rahul = service.register("cust-rahul");
        service.addRecord(priya.id(), "phone", "+91 98765 43210", "support");
        service.addRecord(rahul.id(), "phone", "+91 91234 56789", "support");

        service.shred(priya.id());

        List<RecordView> rahulRecords = service.readRecords(rahul.id());
        assertThat(rahulRecords).singleElement()
                .satisfies(r -> {
                    assertThat(r.readable()).isTrue();
                    assertThat(r.value()).isEqualTo("+91 91234 56789");
                });
    }

    @Test
    void theEncryptedBytesStayInTheDatabaseLikeABackupWould() {
        Subject priya = service.register("cust-priya");
        service.addRecord(priya.id(), "name", "Priya Sharma", "support");

        service.shred(priya.id());

        assertThat(service.rawRecords(priya.id())).singleElement()
                .satisfies(raw -> assertThat(raw.ciphertextBytes()).isGreaterThan(0));
    }

    @Test
    void noNewDataCanBeStoredForAShreddedPerson() {
        Subject priya = service.register("cust-priya");
        service.shred(priya.id());

        assertThatThrownBy(() -> service.addRecord(priya.id(), "name", "Priya", "support"))
                .isInstanceOf(SubjectExceptions.AlreadyShredded.class);
    }

    @Test
    void shreddingTwiceKeepsTheOriginalTimestamp() {
        Subject priya = service.register("cust-priya");
        Instant first = service.shred(priya.id()).shreddedAt();

        Instant second = service.shred(priya.id()).shreddedAt();

        assertThat(second).isEqualTo(first);
    }

    @Test
    void storedRowsNeverContainPlaintext() {
        Subject priya = service.register("cust-priya");
        service.addRecord(priya.id(), "name", "Priya Sharma", "support");

        PersonalRecordRow row = repository.findRecords(priya.id()).getFirst();
        assertThat(new String(row.ciphertext())).doesNotContain("Priya");
        assertThat(row.wrappedDek()).doesNotContain("Priya");
    }

    /** Same behaviour as SubjectRepository, but in plain Java maps so the test needs no database. */
    static class FakeRepository extends SubjectRepository {

        private final Map<UUID, Subject> subjects = new LinkedHashMap<>();
        private final List<PersonalRecordRow> records = new ArrayList<>();

        FakeRepository() {
            super(null);
        }

        @Override
        public void insertSubject(UUID id, String externalRef, String keyName) {
            subjects.put(id, new Subject(id, externalRef, keyName, SubjectStatus.ACTIVE, Instant.now(), null));
        }

        @Override
        public Optional<Subject> findById(UUID id) {
            return Optional.ofNullable(subjects.get(id));
        }

        @Override
        public Optional<Subject> findByExternalRef(String externalRef) {
            return subjects.values().stream().filter(s -> s.externalRef().equals(externalRef)).findFirst();
        }

        @Override
        public List<Subject> findAll() {
            return List.copyOf(subjects.values());
        }

        @Override
        public void markShredded(UUID id, Instant at) {
            Subject s = subjects.get(id);
            subjects.put(id, new Subject(s.id(), s.externalRef(), s.keyName(), SubjectStatus.SHREDDED, s.createdAt(), at));
        }

        @Override
        public void insertRecord(PersonalRecordRow row) {
            records.add(new PersonalRecordRow(row.id(), row.subjectId(), row.field(), row.purpose(),
                    row.wrappedDek(), row.ciphertext(), Instant.now()));
        }

        @Override
        public List<PersonalRecordRow> findRecords(UUID subjectId) {
            return records.stream().filter(r -> r.subjectId().equals(subjectId)).toList();
        }
    }
}
