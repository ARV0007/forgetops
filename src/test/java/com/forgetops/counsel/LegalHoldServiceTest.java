package com.forgetops.counsel;

import com.forgetops.counsel.CounselModel.LegalHold;
import com.forgetops.keyvault.InMemoryKeyVault;
import com.forgetops.lineage.LineageExceptions;
import com.forgetops.lineage.LineageService;
import com.forgetops.subject.SubjectExceptions;
import com.forgetops.subject.SubjectService;
import com.forgetops.testsupport.Fakes.FakeLegalHoldRepository;
import com.forgetops.testsupport.Fakes.FakePassportRepository;
import com.forgetops.testsupport.Fakes.FakeStoreRepository;
import com.forgetops.testsupport.Fakes.FakeSubjectRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Day 10: holds are data placed by people, and every change wakes whatever waits for them. */
class LegalHoldServiceTest {

    private final List<Object> events = new ArrayList<>();
    private LegalHoldService holds;
    private UUID priya;

    @BeforeEach
    void setUp() {
        FakeSubjectRepository subjects = new FakeSubjectRepository();
        FakeStoreRepository stores = new FakeStoreRepository();
        LineageService lineage = new LineageService(new FakePassportRepository(stores), stores, subjects);
        SubjectService subjectService = new SubjectService(subjects, new InMemoryKeyVault(), lineage);
        priya = subjectService.register("cust-priya").id();
        holds = new LegalHoldService(new FakeLegalHoldRepository(), subjectService, stores, events::add);
    }

    @Test
    void placingAHoldRecordsWhoAndWhyAndWakesTheSaga() {
        LegalHold hold = holds.place(priya, List.of("chat.transcripts"), "CC-2026-118", "Refund complaint", "legal-asha");

        assertThat(hold.active()).isTrue();
        assertThat(hold.covers("chat.transcripts")).isTrue();
        assertThat(hold.covers("agent.memory")).isFalse();
        assertThat(holds.active(priya)).containsExactly(hold);
        assertThat(events).containsExactly(new LegalHoldService.HoldsChanged(priya));
    }

    @Test
    void anEmptyStoreListFreezesEverything() {
        LegalHold all = holds.place(priya, List.of(), "GST-AUDIT", "Audit", "legal-asha");
        assertThat(all.covers("billing.invoices")).isTrue();
        assertThat(all.covers("anything.at.all")).isTrue();
    }

    @Test
    void releasingIsRecordedOnceAndASecondReleaseChangesNothing() {
        LegalHold hold = holds.place(priya, List.of("chat.transcripts"), "CC-1", "r", "legal-asha");
        events.clear();

        LegalHold released = holds.release(hold.id(), "legal-vikram");
        LegalHold again = holds.release(hold.id(), "someone-else");

        assertThat(released.active()).isFalse();
        assertThat(released.covers("chat.transcripts")).isFalse();
        assertThat(again.releasedBy()).isEqualTo("legal-vikram");     // the first release stands
        assertThat(events).hasSize(1);
        assertThat(holds.active(priya)).isEmpty();
        assertThat(holds.all(priya)).hasSize(1);                       // history is kept
    }

    @Test
    void badHoldsAreRefused() {
        assertThatThrownBy(() -> holds.place(priya, List.of("s3.mystery"), "CC-1", "r", "legal-asha"))
                .isInstanceOf(LineageExceptions.UnknownStore.class);
        assertThatThrownBy(() -> holds.place(UUID.randomUUID(), List.of(), "CC-1", "r", "legal-asha"))
                .isInstanceOf(SubjectExceptions.NotFound.class);
        assertThatThrownBy(() -> holds.place(priya, List.of(), " ", "r", "legal-asha"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> holds.release(UUID.randomUUID(), "legal-asha"))
                .isInstanceOf(LegalHoldService.NoSuchHold.class);
        assertThat(events).isEmpty();
    }
}
