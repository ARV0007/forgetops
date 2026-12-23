package com.forgetops.tracer;

import com.forgetops.ai.AiConfig.CompanyProperties;
import com.forgetops.ai.ChatModel;
import com.forgetops.ai.TraceLog;
import com.forgetops.cartographer.VectorScanner;
import com.forgetops.company.CompanyBackupService;
import com.forgetops.company.CompanyConnectors.CacheConnector;
import com.forgetops.company.CompanyConnectors.ChatConnector;
import com.forgetops.company.CompanyConnectors.MemoryConnector;
import com.forgetops.company.CompanyConnectors.SummaryConnector;
import com.forgetops.company.CompanyConnectors.TraceConnector;
import com.forgetops.company.CompanyModel.MemoryFact;
import com.forgetops.company.ForgetOpsClient;
import com.forgetops.company.InProcessForgetOpsClient;
import com.forgetops.company.SummaryService;
import com.forgetops.company.SupportAgent;
import com.forgetops.evidence.EvidenceLocker;
import com.forgetops.keyvault.InMemoryKeyVault;
import com.forgetops.lineage.LineageModel.Passport;
import com.forgetops.lineage.LineageService;
import com.forgetops.subject.SubjectService;
import com.forgetops.surgeon.CopyConnector;
import com.forgetops.surgeon.CopyScanner;
import com.forgetops.surgeon.EvidenceStore;
import com.forgetops.surgeon.NeedleFinder;
import com.forgetops.testsupport.AiFakes.FakeChatModel;
import com.forgetops.testsupport.AiFakes.FakeCompanyRepository;
import com.forgetops.testsupport.AiFakes.FakeEmbeddingModel;
import com.forgetops.testsupport.AiFakes.InMemoryVectorStore;
import com.forgetops.testsupport.Fakes.FakeEvidenceRepository;
import com.forgetops.testsupport.Fakes.FakePassportRepository;
import com.forgetops.testsupport.Fakes.FakeStoreRepository;
import com.forgetops.testsupport.Fakes.FakeSubjectRepository;
import com.forgetops.tracer.TracerModel.Action;
import com.forgetops.tracer.TracerModel.ApplyResult;
import com.forgetops.tracer.TracerModel.Finding;
import com.forgetops.tracer.TracerModel.Profile;
import com.forgetops.tracer.TracerModel.TraceResult;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.transaction.support.TransactionOperations;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Rahul writes about Priya without naming her: "my cousin, the lady in Indore who got the wrong size
 * of the blue kurta". Anjali writes about HER OWN wrong-size kurta. Both sound similar to Priya's
 * message; only one of them is about Priya. The judge here is scripted, so each guardrail can be
 * tested on its own.
 */
class TracerTest {

    private static final String PARAPHRASE = "the lady in Indore who got the wrong size of the blue kurta";
    private static final String RAHUL_MSG = "Hello, this is Rahul Verma from Pune. My refund for order 4521 has not "
            + "arrived yet and it has been ten days. My cousin, " + PARAPHRASE + ", said you were quick, so please hurry up.";
    private static final String ANJALI_MSG = "Anjali here from Bhopal. The kurta I ordered also came in the wrong size, can I exchange it?";

    @TempDir
    Path tmp;

    private FakeCompanyRepository repo;
    private TraceLog traces;
    private LineageService lineage;
    private SubjectService subjectService;
    private FakeStoreRepository stores;
    private NeedleFinder needles;
    private List<CopyScanner> scanners;
    private List<CopyConnector> connectors;
    private InMemoryKeyVault keyVault;
    private UUID priya;
    private UUID rahulMessage;
    private UUID anjaliMessage;

    @BeforeEach
    void setUp() {
        FakeSubjectRepository subjects = new FakeSubjectRepository();
        stores = new FakeStoreRepository();
        lineage = new LineageService(new FakePassportRepository(stores), stores, subjects);
        keyVault = new InMemoryKeyVault();
        subjectService = new SubjectService(subjects, keyVault, lineage);
        ForgetOpsClient forgetOps = new InProcessForgetOpsClient(subjects, subjectService, lineage);
        InMemoryVectorStore vectors = new InMemoryVectorStore();
        repo = new FakeCompanyRepository();
        traces = new TraceLog(tmp.resolve("t.jsonl"));
        FakeChatModel chat = new FakeChatModel();
        SupportAgent agent = new SupportAgent(chat, new FakeEmbeddingModel(), vectors, repo, traces, forgetOps,
                new CompanyProperties("unused", 3));

        agent.handle("cust-priya", null,
                "Hi, I am Priya Sharma. My blue kurta (order 7731) arrived in the wrong size. Call me on +91 98765 43210. I live at 12 MG Road, Indore.");
        agent.handle("cust-anjali", null, ANJALI_MSG);
        agent.handle("cust-rahul", null, RAHUL_MSG);
        new CompanyBackupService(vectors, forgetOps).backupVectors();
        priya = subjects.findByExternalRef("cust-priya").orElseThrow().id();
        subjectService.addRecord(priya, "name", "Priya Sharma", "delivery");
        subjectService.addRecord(priya, "address", "12 MG Road, Indore", "delivery");
        rahulMessage = customerMessage("cust-rahul");
        anjaliMessage = customerMessage("cust-anjali");

        connectors = List.of(new ChatConnector(repo), new MemoryConnector(repo), new CacheConnector(repo),
                new TraceConnector(traces),
                new SummaryConnector(repo, new SummaryService(chat, repo, traces, forgetOps), forgetOps,
                        TransactionOperations.withoutTransaction()));
        needles = new NeedleFinder(subjectService, lineage, connectors);
        scanners = new ArrayList<>(connectors);
        scanners.add(new VectorScanner(vectors));
    }

    @Test
    void herDistinguishingDetailsBecomeAnchors() {
        Tracer tracer = tracer(judge(user -> no()));

        assertThat(tracer.profile(priya).anchors()).contains("Priya", "Sharma", "Indore", "7731")
                .doesNotContain("Hi", "My", "Road");
    }

    @Test
    void itFindsHerInRahulsMessageAndLeavesAnjalisLookAlikeAlone() {
        Tracer tracer = tracer(sensibleJudge());

        TraceResult result = tracer.analyse(priya);

        Finding rahul = finding(result, "msg:" + rahulMessage);
        assertThat(rahul.action()).isEqualTo(Action.CUT_OUT);
        assertThat(rahul.spans()).containsExactly(PARAPHRASE);
        Finding anjali = finding(result, "msg:" + anjaliMessage);
        assertThat(anjali.action()).isEqualTo(Action.NONE);
        assertThat(anjali.verdict()).isEqualTo("NO");
        // The vector chunk is adopted: its own step repairs it inside a rebuild (an in-place edit would leave ghosts).
        assertThat(result.findings()).anyMatch(f -> f.store().equals("qdrant.support_chunks") && f.action() == Action.ADOPT);
    }

    @Test
    void aJudgeThatBlamesAnjaliWithoutAnyDetailOfPriyaIsOverruled() {
        // A careless judge says YES to everything and quotes a phrase that fits any wrong-size story.
        Tracer tracer = tracer(judge(user -> yes("came in the wrong size")));

        TraceResult result = tracer.analyse(priya);

        Finding anjali = finding(result, "msg:" + anjaliMessage);
        assertThat(anjali.verdict()).isEqualTo("NO (guardrail: none of the phrases contains a detail of hers)");
        assertThat(anjali.action()).isEqualTo(Action.NONE);
        tracer.apply(priya);
        assertThat(repo.messageContents(List.of(anjaliMessage)).get(anjaliMessage)).isEqualTo(ANJALI_MSG);
    }

    @Test
    void aPhraseWithNoDetailOfHersIsDroppedEvenWhenItRidesAlongWithOneThatHasIt() {
        Tracer tracer = tracer(judge(user -> user.contains("lady in Indore") && !user.contains("DESCRIPTION already found")
                ? "{\"refersToCustomer\": true, \"spans\": [\"" + PARAPHRASE + "\", \"said you were quick\"], \"reason\": \"x\"}"
                : no()));

        tracer.apply(priya);

        assertThat(repo.messageContents(List.of(rahulMessage)).get(rahulMessage))
                .isEqualTo(RAHUL_MSG.replace(PARAPHRASE, "[forgotten]"))      // "said you were quick" stays
                .contains("said you were quick");
    }

    @Test
    void aJudgeThatWouldWipeOutMostOfRahulsMessageIsSentToAHuman() {
        Tracer tracer = tracer(judge(user -> user.contains("lady in Indore") ? yes(RAHUL_MSG) : no()));

        Finding rahul = finding(tracer.analyse(priya), "msg:" + rahulMessage);
        ApplyResult applied = tracer.apply(priya);

        assertThat(rahul.action()).isEqualTo(Action.NEEDS_HUMAN);
        assertThat(rahul.verdict()).contains("cover most of the text");
        assertThat(applied.cutOut()).isZero();
        assertThat(repo.messageContents(List.of(rahulMessage)).get(rahulMessage)).isEqualTo(RAHUL_MSG);
    }

    @Test
    void applyCutsThePhraseEverywhereItAppearsAndASecondRunFindsNothing() throws Exception {
        Tracer tracer = tracer(sensibleJudge());

        ApplyResult first = tracer.apply(priya);

        assertThat(first.cutOut()).isPositive();
        assertThat(repo.messageContents(List.of(rahulMessage)).get(rahulMessage))
                .isEqualTo(RAHUL_MSG.replace(PARAPHRASE, "[forgotten]"));
        assertThat(Files.readString(traces.file())).doesNotContain(PARAPHRASE);    // his log lines too
        assertThat(lineage.liveCopies(priya, "chat.transcripts")).extracting(Passport::locator)
                .contains("msg:" + rahulMessage);                                 // adopted: the receipt will list it
        assertThat(repo.messageContents(List.of(anjaliMessage)).get(anjaliMessage)).isEqualTo(ANJALI_MSG);

        assertThat(tracer.apply(priya).cutOut()).isZero();
    }

    /**
     * Day 10: chat is under a legal hold. The rephrasing in Rahul's message is NOT cut: it is adopted
     * (passport + phrase in the locker), so ERASE_CHAT cuts it once the hold is released. His log lines,
     * which are not held, are cut now.
     */
    @Test
    void insideAHeldStoreARephrasingIsAdoptedForLaterNotCut() throws Exception {
        Tracer tracer = tracer(sensibleJudge());

        ApplyResult applied = tracer.apply(priya, List.of("chat.transcripts"));

        assertThat(repo.messageContents(List.of(rahulMessage)).get(rahulMessage)).isEqualTo(RAHUL_MSG);
        assertThat(lineage.liveCopies(priya, "chat.transcripts")).extracting(Passport::locator)
                .contains("msg:" + rahulMessage);
        assertThat(applied.adopted()).isPositive();
        assertThat(Files.readString(traces.file())).doesNotContain(PARAPHRASE);
    }

    /**
     * The support agent's memory note about Rahul, "Lives in Indore", was MADE FROM his message.
     * The first look says no (a note like that could be about anyone in Indore). The follow-up knows
     * what was found in the message it came from, and cuts it. Rahul's other note is left alone.
     */
    @Test
    void aMemoryNoteMadeFromRahulsMessageGetsAFollowUpLookAndIsCutWhole() {
        Tracer tracer = tracer(judge(user -> {
            boolean followUp = user.contains("DESCRIPTION already found");
            if (followUp && user.contains("\"\"\"\nLives in Indore\n\"\"\"")) {
                return yes("Lives in Indore");
            }
            return !followUp && user.contains("lady in Indore") ? yes(PARAPHRASE) : no();
        }));
        UUID indoreNote = rahulFact("Lives in Indore");
        UUID puneNote = rahulFact("Lives in Pune");

        TraceResult result = tracer.analyse(priya);

        assertThat(result.followUps()).isPositive();
        Finding note = finding(result, "fact:" + indoreNote);
        assertThat(note.verdict()).isEqualTo("YES [follow-up]");
        assertThat(note.action()).isEqualTo(Action.CUT_OUT);          // machine-written: may be cut completely
        assertThat(finding(result, "fact:" + puneNote).action()).isEqualTo(Action.NONE);

        tracer.apply(priya);
        assertThat(repo.facts(List.of(indoreNote)).get(indoreNote)).isEqualTo("[forgotten]");
        assertThat(repo.facts(List.of(puneNote)).get(puneNote)).isEqualTo("Lives in Pune");
    }

    /**
     * The real run on Day 9: the model read "cousin in Indore with wrong size blue kurta" as being about
     * Rahul's cousin, not "the customer", and said no. The words carry the description over anyway.
     */
    @Test
    void aNoteThatCarriesTheDescriptionOverIsCutEvenWhenTheModelSaysNo() {
        Tracer tracer = tracer(judge(user -> !user.contains("DESCRIPTION already found") && user.contains("lady in Indore")
                ? yes(PARAPHRASE) : no()));
        UUID note = rahulNote("reference: cousin in Indore with wrong size blue kurta");

        Finding f = finding(tracer.analyse(priya), "fact:" + note);

        assertThat(f.verdict()).isEqualTo("YES (words carried over) [follow-up]");
        assertThat(f.spans()).containsExactly("Indore with wrong size blue kurta");
        assertThat(f.action()).isEqualTo(Action.CUT_OUT);
        tracer.apply(priya);
        assertThat(repo.facts(List.of(note)).get(note)).isEqualTo("reference: cousin in [forgotten]");
    }

    /**
     * The second Day 9 run: the judge quoted the same description twice, once with "My cousin, " in
     * front. Added up, the two quotes "covered" 63% of Rahul's message (sent to a human), and the two
     * carried-over stretches "covered" 140% of the note (dropped). Counted once, both are fine.
     */
    @Test
    void overlappingQuotesOfTheSameDescriptionAreCountedOnce() {
        String longer = "My cousin, " + PARAPHRASE;
        Tracer tracer = tracer(judge(user -> !user.contains("DESCRIPTION already found") && user.contains("lady in Indore")
                ? "{\"refersToCustomer\": true, \"spans\": [\"" + longer + "\", \"" + PARAPHRASE + "\"], \"reason\": \"x\"}"
                : no()));
        UUID note = rahulNote("reference: cousin in Indore had wrong size blue kurta");

        TraceResult result = tracer.analyse(priya);

        Finding message = finding(result, "msg:" + rahulMessage);
        assertThat(message.action()).isEqualTo(Action.CUT_OUT);
        assertThat(message.spans()).containsExactly(longer);                  // the shorter one is inside it
        Finding f = finding(result, "fact:" + note);
        assertThat(f.action()).isEqualTo(Action.CUT_OUT);
        assertThat(f.spans()).containsExactly("cousin in Indore had wrong size blue kurta");
        tracer.apply(priya);
        assertThat(repo.messageContents(List.of(rahulMessage)).get(rahulMessage))
                .isEqualTo(RAHUL_MSG.replace(longer, "[forgotten]"));
        assertThat(repo.facts(List.of(note)).get(note)).isEqualTo("reference: [forgotten]");
    }

    @Test
    void coverageCountsEachCharacterOnce() {
        String text = "My cousin, the lady in Indore, said hi.";
        List<String> quotes = List.of("My cousin, the lady in Indore", "the lady in Indore", "THE LADY");

        assertThat(ParaphraseJudge.withoutOverlaps(quotes)).containsExactly("My cousin, the lady in Indore");
        assertThat(ParaphraseJudge.covered(text, quotes)).isEqualTo("My cousin, the lady in Indore".length());
    }

    /** A reply written to Priya is hers, even when someone else was mixed into it: the surgeon deletes it. */
    @Test
    void copiesInHerOwnConversationAreLeftToTheSurgeon() {
        UUID priyaReply = repo.messages.stream()
                .filter(m -> m.customerRef().equals("cust-priya") && m.role().equals("agent")).findFirst().orElseThrow().id();
        UUID anjali = lineage.occupants("chat.transcripts", "msg:" + anjaliMessage).subjects().getFirst().subjectId();
        lineage.adopt(anjali, "chat.transcripts", "msg:" + priyaReply, "test");        // "shared" on paper
        Tracer tracer = tracer(judge(user -> yes("Priya Sharma")));

        TraceResult result = tracer.analyse(priya);

        assertThat(result.findings()).noneMatch(f -> f.locator().equals("msg:" + priyaReply));
    }

    @Test
    void wordsCarryOverOnlyWithOneOfHerDetailsAndMostOfTheDescription() {
        Profile her = new Profile(List.of(), List.of(), Set.of("Indore", "Priya", "Sharma", "7731"), Set.of());

        assertThat(ParaphraseJudge.carriedOver(PARAPHRASE, "reference: cousin in Indore with wrong size blue kurta", her))
                .contains("Indore with wrong size blue kurta");
        assertThat(ParaphraseJudge.carriedOver(PARAPHRASE, "Lives in Indore", her)).isEmpty();          // 1 of 5 words
        assertThat(ParaphraseJudge.carriedOver(PARAPHRASE, "problem: wrong size blue kurta", her)).isEmpty(); // none of hers
        assertThat(ParaphraseJudge.carriedOver(PARAPHRASE,
                "Indore. " + "x".repeat(200) + " wrong size of a blue kurta", her)).isEmpty();             // too far apart
    }

    @Test
    void aFollowUpThatPointsAtNoDetailOfHersChangesNothing() {
        // A careless follow-up judge says yes to every note made from Rahul's message.
        Tracer tracer = tracer(judge(user -> user.contains("DESCRIPTION already found") ? yes("Lives in Pune")
                : user.contains("lady in Indore") ? yes(PARAPHRASE) : no()));
        UUID puneNote = rahulFact("Lives in Pune");

        TraceResult result = tracer.analyse(priya);
        tracer.apply(priya);

        assertThat(result.followUps()).isPositive();
        assertThat(finding(result, "fact:" + puneNote).action()).isEqualTo(Action.NONE);   // "Pune" is no detail of hers
        assertThat(repo.facts(List.of(puneNote)).get(puneNote)).isEqualTo("Lives in Pune");
    }

    /** ForgetOps' own notes about her are kept the way it asks everyone else to keep data. */
    @Test
    void confirmedPhrasesGoIntoAnEncryptedLockerThatDiesWithHerKey() {
        EvidenceLocker locker = new EvidenceLocker(new FakeEvidenceRepository(), subjectService, keyVault, lineage);
        Tracer tracer = new Tracer(subjectService, lineage, stores, needles, scanners, connectors,
                new FakeEmbeddingModel(), sensibleJudge(), locker, 0.1, 20, 20);

        ApplyResult applied = tracer.apply(priya);

        assertThat(applied.evidenceKept()).isEqualTo(1);
        assertThat(locker.phrases(priya)).containsExactly(PARAPHRASE);
        // Every later step's needles now include the phrase (e.g. the vector repair).
        assertThat(new NeedleFinder(subjectService, lineage, connectors, locker).needlesFor(priya)).contains(PARAPHRASE);
        assertThat(lineage.liveCopies(priya, EvidenceLocker.STORE)).hasSize(1);
        assertThat(tracer.apply(priya).evidenceKept()).isZero();       // a retried step keeps nothing twice

        subjectService.shred(priya);

        assertThat(locker.phrases(priya)).isEmpty();
        assertThat(locker.status(priya).kept()).isEqualTo(1);
        assertThat(locker.status(priya).readable()).isZero();
        assertThat(lineage.liveCopies(priya, EvidenceLocker.STORE)).isEmpty();   // NEUTRALIZED with her records
    }

    // ---------------------------------------------------------------- helpers

    private Tracer tracer(ChatModel judge) {
        return new Tracer(subjectService, lineage, stores, needles, scanners, connectors, new FakeEmbeddingModel(),
                judge, EvidenceStore.NONE, 0.1, 20, 20);
    }

    /** A memory note about Rahul, made (by lineage) from his message. */
    private UUID rahulNote(String text) {
        UUID id = UUID.randomUUID();
        List<UUID> from = repo.messages.stream().filter(m -> m.id().equals(rahulMessage)).findFirst().orElseThrow().passportIds();
        List<UUID> passports = lineage.derive("agent.memory", "fact:" + id, "support", from).stream().map(Passport::id).toList();
        repo.insertMemory(new MemoryFact(id, "cust-rahul", text, passports, null));
        return id;
    }

    private UUID rahulFact(String fact) {
        return repo.memory.stream()
                .filter(f -> f.customerRef().equals("cust-rahul") && f.fact().equals(fact))
                .findFirst().orElseThrow().id();
    }

    private UUID customerMessage(String customerRef) {
        return repo.messages.stream()
                .filter(m -> m.customerRef().equals(customerRef) && m.role().equals("customer"))
                .findFirst().orElseThrow().id();
    }

    private static Finding finding(TraceResult result, String locator) {
        return result.findings().stream().filter(f -> f.locator().equals(locator)).findFirst().orElseThrow();
    }

    /** Says YES, quoting the phrase, only when the excerpt contains Rahul's description of her. */
    private static ChatModel sensibleJudge() {
        return judge(user -> user.contains("lady in Indore") ? yes(PARAPHRASE) : no());
    }

    private static String yes(String span) {
        return "{\"refersToCustomer\": true, \"spans\": [\"" + span + "\"], \"reason\": \"Describes her\"}";
    }

    private static String no() {
        return "{\"refersToCustomer\": false, \"spans\": [], \"reason\": \"A different customer\"}";
    }

    /** A judge whose JSON answer depends only on the user message (facts + excerpt). */
    private static ChatModel judge(Function<String, String> answer) {
        return new ChatModel() {
            @Override
            public String chat(List<Message> messages) {
                return "";
            }

            @Override
            public String chatJson(List<Message> messages, Map<String, Object> jsonSchema) {
                return answer.apply(messages.get(messages.size() - 1).content());
            }

            @Override
            public String modelName() {
                return "fake-judge";
            }
        };
    }
}
