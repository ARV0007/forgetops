package com.forgetops.surgeon;

import com.forgetops.keyvault.InMemoryKeyVault;
import com.forgetops.lineage.LineageService;
import com.forgetops.subject.SubjectService;
import com.forgetops.testsupport.Fakes.FakePassportRepository;
import com.forgetops.testsupport.Fakes.FakeStoreRepository;
import com.forgetops.testsupport.Fakes.FakeSubjectRepository;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class NeedleFinderTest {

    @Test
    void phoneNumbersComeInTheSpellingsAnLlmMightUse() {
        assertThat(NeedleFinder.phones("Call me on +91 98765 43210 after 6"))
                .contains("+91 98765 43210", "919876543210", "9876543210", "98765 43210", "98765-43210");
        assertThat(NeedleFinder.phones("Order 7731 arrived on 2026-12-21")).isEmpty();   // not phone numbers
    }

    /**
     * The third Day 9 run: the Tracer had already cut "Hi, I am Priya Sharma." out of Anjali's prompt log,
     * so Priya's whole message no longer matched, and "My blue kurta (order 7731)..." stayed behind.
     * Each sentence of her message is a needle too.
     */
    @Test
    void herSentencesStillMatchAfterAnEarlierStepCutOneOfThem() {
        String message = "Hi, I am Priya Sharma. My blue kurta (order 7731) arrived in the wrong size. "
                + "Please call me on +91 98765 43210 in the evening. Thanks!";
        List<String> sentences = NeedleFinder.sentences(message);
        assertThat(sentences).containsExactly("Hi, I am Priya Sharma.",
                "My blue kurta (order 7731) arrived in the wrong size.",
                "Please call me on +91 98765 43210 in the evening.");               // "Thanks!" is too short

        String log = "Similar past messages: - [forgotten] My blue kurta (order 7731) arrived in the wrong size. "
                + "Please call me on +91 98765 43210 in the evening. Thanks!";
        List<String> needles = new java.util.ArrayList<>(sentences);
        needles.add(message);
        assertThat(Redaction.redact(log, needles)).doesNotContain("7731", "blue kurta", "98765");
    }

    @Test
    void nameWordsAreNeedlesButShortWordsAreNot() {
        assertThat(NeedleFinder.words("Priya Sharma")).containsExactly("Priya", "Sharma");
        assertThat(NeedleFinder.words("Al Bo")).isEmpty();
    }

    @Test
    void needlesComeFromHerDecryptedRecordsHerIdAndHerOwnMessages() {
        FakeSubjectRepository subjectRepo = new FakeSubjectRepository();
        FakeStoreRepository stores = new FakeStoreRepository();
        LineageService lineage = new LineageService(new FakePassportRepository(stores), stores, subjectRepo);
        SubjectService subjects = new SubjectService(subjectRepo, new InMemoryKeyVault(), lineage);
        SurgeonEraserTest.MapConnector chat = new SurgeonEraserTest.MapConnector("chat.transcripts");

        UUID priya = subjects.register("cust-priya").id();
        subjects.addRecord(priya, "name", "Priya Sharma", "support");
        subjects.addRecord(priya, "address", "12 MG Road, Indore", "delivery");
        lineage.recordOriginal(priya, "chat.transcripts", "msg:1", "support");
        chat.copies.put("msg:1", "Hi! Mail me at priya.s@example.com or call +91 98765 43210");

        List<String> needles = new NeedleFinder(subjects, lineage, List.of(chat)).needlesFor(priya);

        assertThat(needles).contains("cust-priya", "Priya Sharma", "Priya", "Sharma", "12 MG Road, Indore",
                "priya.s@example.com", "9876543210", "Hi! Mail me at priya.s@example.com or call +91 98765 43210");
        assertThat(needles.get(0)).startsWith("Hi! Mail me");   // longest first
    }
}
