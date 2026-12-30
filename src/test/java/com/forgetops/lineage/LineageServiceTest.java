package com.forgetops.lineage;

import com.forgetops.lineage.LineageModel.Passport;
import com.forgetops.lineage.LineageModel.PassportKind;
import com.forgetops.lineage.LineageModel.PassportStatus;
import com.forgetops.lineage.LineageViews.Descendant;
import com.forgetops.lineage.LineageViews.SubjectLineage;
import com.forgetops.subject.SubjectExceptions;
import com.forgetops.testsupport.Fakes.FakePassportRepository;
import com.forgetops.testsupport.Fakes.FakeStoreRepository;
import com.forgetops.testsupport.Fakes.FakeSubjectRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Taint propagation: whatever is made from a person's data carries that person's passport,
 * and nothing ever carries a passport for someone whose data did not go into it.
 */
class LineageServiceTest {

    private LineageService lineage;
    private FakePassportRepository passports;
    private UUID priya;
    private UUID rahul;
    private Passport priyaChat;
    private Passport rahulChat;

    @BeforeEach
    void setUp() {
        FakeSubjectRepository subjects = new FakeSubjectRepository();
        FakeStoreRepository stores = new FakeStoreRepository();
        passports = new FakePassportRepository(stores);
        lineage = new LineageService(passports, stores, subjects);

        priya = UUID.randomUUID();
        rahul = UUID.randomUUID();
        subjects.insertSubject(priya, "cust-priya", "subject-" + priya);
        subjects.insertSubject(rahul, "cust-rahul", "subject-" + rahul);

        priyaChat = lineage.recordOriginal(priya, "chat.transcripts", "chat-1/msg-1", "support");
        rahulChat = lineage.recordOriginal(rahul, "chat.transcripts", "chat-2/msg-1", "support");
    }

    @Test
    void aChunkMadeFromPriyasChatCarriesOnlyPriya() {
        List<Passport> created = lineage.derive("qdrant.support_chunks", "chunk-1", "support", List.of(priyaChat.id()));

        assertThat(created).singleElement().satisfies(p -> {
            assertThat(p.subjectId()).isEqualTo(priya);
            assertThat(p.kind()).isEqualTo(PassportKind.DERIVED);
            assertThat(p.derivedFrom()).containsExactly(priyaChat.id());
        });
    }

    @Test
    void aSummaryOfBothChatsGetsOnePassportPerPersonWithNoCrossContamination() {
        List<Passport> created = lineage.derive("agent.summaries", "weekly-2026-51", "analytics",
                List.of(priyaChat.id(), rahulChat.id()));

        assertThat(created).hasSize(2);
        Passport forPriya = created.stream().filter(p -> p.subjectId().equals(priya)).findFirst().orElseThrow();
        Passport forRahul = created.stream().filter(p -> p.subjectId().equals(rahul)).findFirst().orElseThrow();
        assertThat(forPriya.derivedFrom()).containsExactly(priyaChat.id());
        assertThat(forRahul.derivedFrom()).containsExactly(rahulChat.id());
    }

    @Test
    void taintFlowsThroughSeveralHops() {
        List<Passport> summary = lineage.derive("agent.summaries", "weekly-2026-51", "analytics",
                List.of(priyaChat.id(), rahulChat.id()));
        List<Passport> cached = lineage.derive("cache.answers", "q:refund-status", "support",
                summary.stream().map(Passport::id).toList());

        assertThat(cached).extracting(Passport::subjectId).containsExactlyInAnyOrder(priya, rahul);

        List<Descendant> fromPriyasChat = lineage.descendants(priyaChat.id());
        assertThat(fromPriyasChat).extracting(d -> d.passport().store())
                .containsExactly("agent.summaries", "cache.answers");
        assertThat(fromPriyasChat).extracting(Descendant::depth).containsExactly(1, 2);
    }

    @Test
    void lineageAnswersWherePriyaLives() {
        lineage.derive("qdrant.support_chunks", "chunk-1", "support", List.of(priyaChat.id()));
        lineage.derive("agent.memory", "fact-7", "support", List.of(priyaChat.id()));

        SubjectLineage map = lineage.lineage(priya);

        assertThat(map.totalCopies()).isEqualTo(3);
        assertThat(map.copiesByStore()).containsOnlyKeys("chat.transcripts", "qdrant.support_chunks", "agent.memory");
        assertThat(map.mermaid()).startsWith("flowchart LR").contains("-->");
    }

    @Test
    void occupantsListsEveryoneInsideASharedCopy() {
        lineage.derive("agent.summaries", "weekly-2026-51", "analytics", List.of(priyaChat.id(), rahulChat.id()));

        assertThat(lineage.occupants("agent.summaries", "weekly-2026-51").subjects())
                .extracting(o -> o.externalRef())
                .containsExactlyInAnyOrder("cust-priya", "cust-rahul");
    }

    @Test
    void cryptoShreddingOnlyNeutralizesCopiesAKeyCanReach() {
        Passport record = lineage.recordOriginal(priya, "postgres.personal_record", "rec-1", "support");
        lineage.derive("backups.postgres", "backup-2026-12-20", "backup", List.of(record.id()));
        lineage.derive("qdrant.support_chunks", "chunk-1", "support", List.of(priyaChat.id()));

        int neutralized = lineage.neutralizeCryptoShredded(priya);

        assertThat(neutralized).isEqualTo(2);                 // the record and its backup
        assertThat(lineage.countLive(priya)).isEqualTo(2);    // the chat and the chunk are still readable
        assertThat(lineage.lineage(priya).copiesByStatus())
                .containsEntry(PassportStatus.NEUTRALIZED, 2L)
                .containsEntry(PassportStatus.LIVE, 2L);
    }

    @Test
    void nothingCanBeDerivedFromForgottenData() {
        Passport record = lineage.recordOriginal(priya, "postgres.personal_record", "rec-1", "support");
        lineage.neutralizeCryptoShredded(priya);

        assertThatThrownBy(() -> lineage.derive("cache.answers", "q:1", "support", List.of(record.id())))
                .isInstanceOf(LineageExceptions.SourceNotLive.class);
    }

    /** Day 24, found by the demo: the same question again after an erasure made the chat fail for a living customer. */
    @Test
    void aNewCopyInThePlaceOfAnErasedOneGetsItsOwnPassportAndTheOldOneStaysAsProof() {
        Passport first = lineage.derive("cache.answers", "q:1", "support", List.of(priyaChat.id(), rahulChat.id())).getLast();
        lineage.markErasedCopies("cache.answers", List.of("q:1"));          // Priya is forgotten; the shared answer goes

        Passport second = lineage.derive("cache.answers", "q:1", "support", List.of(rahulChat.id())).getFirst();

        assertThat(second.id()).isNotEqualTo(first.id());
        assertThat(lineage.liveCopies(rahul, "cache.answers")).extracting(Passport::id).containsExactly(second.id());
        assertThat(lineage.liveCopies(priya, "cache.answers")).isEmpty();
        assertThat(passports.findById(first.id()).orElseThrow().status()).isEqualTo(PassportStatus.ERASED);
        // One living passport per place is still the limit, and an adopted copy is the living one.
        assertThatThrownBy(() -> lineage.recordOriginal(rahul, "cache.answers", "q:1", "support"))
                .isInstanceOf(LineageExceptions.CopyAlreadyRegistered.class);
        assertThat(lineage.adopt(rahul, "cache.answers", "q:1", "support").id()).isEqualTo(second.id());
    }

    @Test
    void unknownStoresMissingPassportsAndDuplicatesAreRejected() {
        assertThatThrownBy(() -> lineage.recordOriginal(priya, "s3.mystery-bucket", "x", "support"))
                .isInstanceOf(LineageExceptions.UnknownStore.class);
        assertThatThrownBy(() -> lineage.derive("cache.answers", "q:1", "support", List.of(UUID.randomUUID())))
                .isInstanceOf(LineageExceptions.PassportNotFound.class);
        assertThatThrownBy(() -> lineage.recordOriginal(priya, "chat.transcripts", "chat-1/msg-1", "support"))
                .isInstanceOf(LineageExceptions.CopyAlreadyRegistered.class);
        assertThatThrownBy(() -> lineage.recordOriginal(UUID.randomUUID(), "chat.transcripts", "x", "support"))
                .isInstanceOf(SubjectExceptions.NotFound.class);
    }
}
