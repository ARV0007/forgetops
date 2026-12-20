package com.forgetops.subject;

import com.forgetops.keyvault.InMemoryKeyVault;
import com.forgetops.lineage.LineageService;
import com.forgetops.subject.SubjectViews.RecordView;
import com.forgetops.subject.SubjectViews.ShredResult;
import com.forgetops.testsupport.Fakes.FakePassportRepository;
import com.forgetops.testsupport.Fakes.FakeStoreRepository;
import com.forgetops.testsupport.Fakes.FakeSubjectRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The whole Day 1 story in one test class: Priya and Rahul both share data,
 * Priya asks to be forgotten, and only Priya disappears.
 */
class CryptoShreddingFlowTest {

    private FakeSubjectRepository repository;
    private LineageService lineage;
    private SubjectService service;

    @BeforeEach
    void setUp() {
        repository = new FakeSubjectRepository();
        FakeStoreRepository stores = new FakeStoreRepository();
        lineage = new LineageService(new FakePassportRepository(stores), stores, repository);
        service = new SubjectService(repository, new InMemoryKeyVault(), lineage);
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

    @Test
    void everyStoredFieldGetsAPassportAutomatically() {
        Subject priya = service.register("cust-priya");
        service.addRecord(priya.id(), "name", "Priya Sharma", "support");
        service.addRecord(priya.id(), "phone", "+91 98765 43210", "support");

        assertThat(lineage.lineage(priya.id()).copiesByStore())
                .containsOnlyKeys(SubjectService.RECORD_STORE)
                .extractingByKey(SubjectService.RECORD_STORE)
                .satisfies(copies -> assertThat(copies).hasSize(2));
    }

    @Test
    void shredReportsWhatTheKeyCouldNotReach() {
        Subject priya = service.register("cust-priya");
        service.addRecord(priya.id(), "name", "Priya Sharma", "support");
        lineage.recordOriginal(priya.id(), "chat.transcripts", "chat-1/msg-1", "support");

        ShredResult result = service.shred(priya.id());

        assertThat(result.copiesNeutralized()).isEqualTo(1);   // the encrypted record
        assertThat(result.copiesStillLive()).isEqualTo(1);     // the plaintext chat message
    }
}
