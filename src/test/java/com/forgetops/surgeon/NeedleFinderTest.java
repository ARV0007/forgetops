package com.forgetops.surgeon;

import com.forgetops.company.ReturnsConnector;
import com.forgetops.company.ReturnsRepository;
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

    /** Day 19: with a thousand customers, "where is my order?" would point at everyone who ever asked. */
    @Test
    void whatEverybodySaysIsNotHerData() {
        FakeSubjectRepository subjectRepo = new FakeSubjectRepository();
        FakeStoreRepository stores = new FakeStoreRepository();
        LineageService lineage = new LineageService(new FakePassportRepository(stores), stores, subjectRepo);
        SubjectService subjects = new SubjectService(subjectRepo, new InMemoryKeyVault(), lineage);
        java.util.Map<String, CopyConnector.Echo> echoes = new java.util.HashMap<>();
        SurgeonEraserTest.MapConnector chat = new SurgeonEraserTest.MapConnector("chat.transcripts") {
            @Override
            public Echo echo(String phrase, String subjectRef) {
                assertThat(subjectRef).isEqualTo("cust-priya");
                return echoes.getOrDefault(phrase, Echo.NOBODY);
            }
        };
        UUID priya = subjects.register("cust-priya").id();
        subjects.addRecord(priya, "name", "Priya Sharma", "support");
        lineage.recordOriginal(priya, "chat.transcripts", "msg:1", "support");
        lineage.recordOriginal(priya, "chat.transcripts", "msg:2", "support");
        String common = "The parcel never arrived at all.";
        String quoted = "My blue kurta has a hole in the left sleeve.";
        String withName = "I am Priya Sharma from the shop.";
        String withNumber = "It was order 773112 last week.";
        chat.copies.put("msg:1", String.join(" ", common, quoted, withName, withNumber));
        chat.copies.put("msg:2", "Where is my order please?");
        echoes.put(common, new CopyConnector.Echo(2, 0));                       // two others wrote it too
        echoes.put(quoted, new CopyConnector.Echo(1, 0));                       // one: could be quoting her
        echoes.put(withName, new CopyConnector.Echo(5, 5));
        echoes.put(withNumber, new CopyConnector.Echo(5, 5));
        echoes.put("Where is my order please?", new CopyConnector.Echo(1, 1));  // someone sent exactly this message

        List<String> needles = new NeedleFinder(subjects, lineage, List.of(chat)).needlesFor(priya);

        assertThat(needles).contains(quoted, withName, withNumber, chat.copies.get("msg:1"))
                .doesNotContain(common, "Where is my order please?");
    }

    /** Day 24: buyer and gift receiver return the same order in the same words. His request is not a copy of hers. */
    @Test
    void anIdenticalReturnOfAnotherCustomerIsTheirsUnlessItNamesHer() {
        FakeSubjectRepository subjectRepo = new FakeSubjectRepository();
        FakeStoreRepository stores = new FakeStoreRepository();
        LineageService lineage = new LineageService(new FakePassportRepository(stores), stores, subjectRepo);
        SubjectService subjects = new SubjectService(subjectRepo, new InMemoryKeyVault(), lineage);
        java.util.List<ReturnsRepository.ReturnRequest> rows = new java.util.ArrayList<>();
        ReturnsConnector returns = new ReturnsConnector(new ReturnsRepository(null) {
            @Override
            public List<ReturnRequest> all() {
                return rows;
            }
        });
        UUID priya = subjects.register("cust-priya").id();
        for (String reason : List.of("Wrong size", "Call me on +91 98765 43210")) {
            UUID hers = UUID.randomUUID();
            rows.add(new ReturnsRepository.ReturnRequest(hers, "cust-priya", "773112", reason, "14 MG Road, Indore 452001"));
            rows.add(new ReturnsRepository.ReturnRequest(UUID.randomUUID(), "cust-rahul", "773112", reason, "14 MG Road, Indore 452001"));
            lineage.recordOriginal(priya, "returns.requests", "return:" + hers, "delivery");
        }

        List<String> needles = new NeedleFinder(subjects, lineage, List.of(returns)).needlesFor(priya);

        assertThat(needles).noneMatch(n -> n.contains("Wrong size")).anyMatch(n -> n.contains("Call me on"));
        assertThat(needles).contains("+91 98765 43210");
    }
}
