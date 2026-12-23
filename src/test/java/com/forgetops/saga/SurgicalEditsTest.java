package com.forgetops.saga;

import com.forgetops.ai.AiConfig.CompanyProperties;
import com.forgetops.ai.TraceLog;
import com.forgetops.cartographer.Cartographer;
import com.forgetops.cartographer.Classifier;
import com.forgetops.cartographer.ShadowAdopter;
import com.forgetops.cartographer.VectorScanner;
import com.forgetops.company.CompanyBackupService;
import com.forgetops.company.CompanyConnectors.CacheConnector;
import com.forgetops.company.CompanyConnectors.ChatConnector;
import com.forgetops.company.CompanyConnectors.MemoryConnector;
import com.forgetops.company.CompanyConnectors.SummaryConnector;
import com.forgetops.company.CompanyConnectors.TraceConnector;
import com.forgetops.company.CompanyModel.ChatMessage;
import com.forgetops.company.CompanyModel.Summary;
import com.forgetops.company.CustomerHistoryAssistant;
import com.forgetops.company.ForgetOpsClient;
import com.forgetops.company.InProcessForgetOpsClient;
import com.forgetops.company.SummaryService;
import com.forgetops.company.SupportAgent;
import com.forgetops.erasure.VectorErasureService;
import com.forgetops.keyvault.InMemoryKeyVault;
import com.forgetops.lineage.LineageService;
import com.forgetops.regression.GoldenModel.GoldenQuestion;
import com.forgetops.regression.GoldenModel.Run;
import com.forgetops.regression.GoldenModel.RunRequest;
import com.forgetops.regression.GoldenModel.Verdict;
import com.forgetops.regression.GoldenRegression;
import com.forgetops.subject.SubjectService;
import com.forgetops.surgeon.CopyConnector;
import com.forgetops.surgeon.CopyScanner;
import com.forgetops.surgeon.NeedleFinder;
import com.forgetops.surgeon.SurgeonConfig;
import com.forgetops.testsupport.AiFakes.FakeChatModel;
import com.forgetops.testsupport.AiFakes.FakeCompanyRepository;
import com.forgetops.testsupport.AiFakes.FakeEmbeddingModel;
import com.forgetops.testsupport.AiFakes.InMemoryVectorStore;
import com.forgetops.testsupport.CartographerFakes.InMemoryDiscoveredLocations;
import com.forgetops.testsupport.CartographerFakes.InMemoryLocationSource;
import com.forgetops.testsupport.Fakes.FakeGoldenRepository;
import com.forgetops.testsupport.Fakes.FakePassportRepository;
import com.forgetops.testsupport.Fakes.FakeStoreRepository;
import com.forgetops.testsupport.Fakes.FakeSubjectRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.transaction.support.TransactionOperations;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Day 9 end to end: Meena chats first, then Priya, Anjali, and Rahul, whose message names Priya.
 * After her erasure Rahul keeps his message, his vector chunk and his summary line, each with only her
 * details cut out; Anjali's and Meena's data is untouched byte for byte; Priya's own conversation is
 * gone even though Meena's chunk was retrieved into it; and golden questions still get their facts.
 */
class SurgicalEditsTest {

    private static final String COLLECTION = "support_chunks";
    private static final String MEENA_MSG = "Namaste, this is Meena from Jaipur. Please change the address for order 6610.";
    private static final String PRIYA_MSG =
            "Hi, I am Priya Sharma. Call me on +91 98765 43210 in the evening. I live at 12 MG Road, Indore.";
    private static final String ANJALI_MSG = "Anjali from Bhopal here, my kurta came in the wrong size.";
    private static final String RAHUL_MSG = "Hello, this is Rahul from Pune. My refund for order 4521 is late. "
            + "My friend Priya Sharma (98765 43210) recommended your shop.";
    private static final String RAHUL_CLEAN = "Hello, this is Rahul from Pune. My refund for order 4521 is late. "
            + "My friend [forgotten] ([forgotten]) recommended your shop.";
    private static final List<GoldenQuestion> GOLDEN = List.of(
            new GoldenQuestion("meena-order", "cust-meena", "Which order?", List.of("6610", "Jaipur")),
            new GoldenQuestion("anjali-city", "cust-anjali", "Which city is the customer from?", List.of("Bhopal")),
            new GoldenQuestion("rahul-order", "cust-rahul", "What is the order number, and where do they live?",
                    List.of("4521", "Pune")));

    @TempDir
    Path tmp;

    private LineageService lineage;
    private SubjectService subjectService;
    private InMemoryVectorStore vectors;
    private FakeCompanyRepository repo;
    private TraceLog traces;
    private List<StoreEraser> erasers;
    private GoldenRegression golden;
    private UUID priya;

    @BeforeEach
    void setUp() {
        FakeSubjectRepository subjects = new FakeSubjectRepository();
        FakeStoreRepository stores = new FakeStoreRepository();
        lineage = new LineageService(new FakePassportRepository(stores), stores, subjects);
        InMemoryKeyVault keyVault = new InMemoryKeyVault();
        subjectService = new SubjectService(subjects, keyVault, lineage);
        ForgetOpsClient forgetOps = new InProcessForgetOpsClient(subjects, subjectService, lineage);
        vectors = new InMemoryVectorStore();
        repo = new FakeCompanyRepository();
        traces = new TraceLog(tmp.resolve("t.jsonl"));
        FakeChatModel chat = new FakeChatModel();
        SupportAgent agent = new SupportAgent(chat, new FakeEmbeddingModel(), vectors, repo, traces, forgetOps,
                new CompanyProperties("unused", 3));
        SummaryService summaries = new SummaryService(chat, repo, traces, forgetOps);

        agent.handle("cust-meena", null, MEENA_MSG);
        agent.handle("cust-priya", null, PRIYA_MSG);
        agent.handle("cust-anjali", null, ANJALI_MSG);
        agent.handle("cust-rahul", null, RAHUL_MSG);
        new CompanyBackupService(vectors, forgetOps).backupVectors();
        summaries.run("2026-12-22");
        priya = subjects.findByExternalRef("cust-priya").orElseThrow().id();
        subjectService.addRecord(priya, "name", "Priya Sharma", "delivery");
        subjectService.addRecord(priya, "phone", "+91 98765 43210", "delivery");

        List<CopyConnector> connectors = List.of(
                new ChatConnector(repo), new MemoryConnector(repo), new CacheConnector(repo),
                new TraceConnector(traces),
                new SummaryConnector(repo, summaries, forgetOps, TransactionOperations.withoutTransaction()));
        NeedleFinder needles = new NeedleFinder(subjectService, lineage, connectors);
        List<CopyScanner> scanners = new ArrayList<>(connectors);
        scanners.add(new VectorScanner(vectors));
        Cartographer cartographer = new Cartographer(needles, scanners, new InMemoryLocationSource(),
                new Classifier(chat), new InMemoryDiscoveredLocations(), lineage, stores);
        SurgeonConfig surgeon = new SurgeonConfig();
        erasers = List.of(
                new ShadowAdopter(cartographer),
                new VectorPurgeEraser(new VectorErasureService(vectors, lineage, new FakeEmbeddingModel()), needles),
                surgeon.scrubTraces(connectors, lineage, needles),
                surgeon.dropCache(connectors, lineage, needles),
                surgeon.forgetMemory(connectors, lineage, needles),
                surgeon.eraseChat(connectors, lineage, needles),
                surgeon.editSummaries(connectors, lineage, needles),
                new KeyShredEraser(subjectService));
        golden = new GoldenRegression(new CustomerHistoryAssistant(chat, repo), new FakeGoldenRepository());
    }

    @Test
    void rahulKeepsEverythingWithOnlyHerCutOutAndAnjaliKeepsEveryByte() throws Exception {
        UUID rahulPoint = point("cust-rahul");
        UUID anjaliPoint = point("cust-anjali");
        float[] anjaliVector = vectors.vectorOf(COLLECTION, anjaliPoint).clone();
        float[] rahulVector = vectors.vectorOf(COLLECTION, rahulPoint).clone();
        Map<UUID, String> anjaliChat = chatOf("cust-anjali");
        Map<UUID, String> meenaChat = chatOf("cust-meena");
        Summary summaryBefore = repo.summaries.getFirst();
        assertThat(golden.run("day9", new RunRequest("before", null, GOLDEN)).passed()).isTrue();

        eraseHer();

        // Rahul: his message and his vector chunk are kept, with her name and phone cut out...
        assertThat(customerMessage("cust-rahul")).isEqualTo(RAHUL_CLEAN);
        assertThat(chunkText(rahulPoint)).isEqualTo(RAHUL_CLEAN);
        assertThat(vectors.vectorOf(COLLECTION, rahulPoint)).isNotEqualTo(rahulVector);    // embedded again
        assertThat(vectors.ghosts(COLLECTION)).isEmpty();
        // ...Anjali: not one byte changed, not even her vector.
        assertThat(chatOf("cust-anjali")).isEqualTo(anjaliChat);
        assertThat(chatOf("cust-meena")).isEqualTo(meenaChat);
        assertThat(chunkText(anjaliPoint)).isEqualTo(ANJALI_MSG);
        assertThat(vectors.vectorOf(COLLECTION, anjaliPoint)).isEqualTo(anjaliVector);
        assertThat(vectors.count(COLLECTION)).isEqualTo(3);
        // Priya's own conversation is gone, although Meena's chunk was retrieved into the reply to her.
        assertThat(chatOf("cust-priya")).isEmpty();

        // The summary: same row, her line gone, Anjali's line identical, Rahul's line edited only where it named her.
        Summary summary = repo.summaries.getFirst();
        assertThat(repo.summaries).hasSize(1);
        assertThat(summary.id()).isEqualTo(summaryBefore.id());
        assertThat(summary.lines()).containsExactly(
                summaryBefore.lines().get(0),
                summaryBefore.lines().get(2),
                "- cust-rahul: " + RAHUL_CLEAN);
        assertThat(summary.lineOwners()).containsExactly("cust-meena", "cust-anjali", "cust-rahul");

        // Golden questions: Anjali's answer is byte-for-byte the same; Rahul's evidence was edited but kept its facts.
        Run after = golden.run("day9", new RunRequest("after", "before", GOLDEN));
        assertThat(after.comparisons()).extracting(c -> c.id() + "=" + c.verdict())
                .containsExactly("meena-order=" + Verdict.UNCHANGED, "anjali-city=" + Verdict.UNCHANGED,
                        "rahul-order=" + Verdict.EDITED_FACTS_KEPT);
        assertThat(after.passed()).isTrue();

        // And nothing of hers is left anywhere, nor LIVE in any passport.
        assertThat(everythingTheCompanyHolds()).doesNotContainIgnoringCase("98765 43210", "Priya", "Sharma", "12 MG Road");
        assertThat(lineage.countLive(priya)).isZero();
    }

    /**
     * Meena chatted first, so her chunk was retrieved into Priya's prompt: the reply to Priya and its log
     * line carry Meena's passport too. They are still Priya's conversation, so they are deleted, not
     * just redacted, and Meena's passports on them say so.
     */
    @Test
    void herOwnConversationIsDeletedEvenWhenSomeoneElsesChunkWasRetrievedIntoIt() throws Exception {
        UUID meena = lineage.occupants("chat.transcripts", "msg:" + chatOf("cust-meena").keySet().iterator().next())
                .subjects().getFirst().subjectId();
        ChatMessage reply = repo.messages.stream()
                .filter(m -> m.customerRef().equals("cust-priya") && m.role().equals("agent")).findFirst().orElseThrow();
        assertThat(lineage.occupants("chat.transcripts", "msg:" + reply.id()).subjects())
                .extracting(o -> o.subjectId()).contains(priya, meena);                 // shared on paper...
        long priyaLogLines = Files.readAllLines(traces.file()).stream().filter(l -> l.contains("\"customer\":\"cust-priya\"")).count();
        assertThat(priyaLogLines).isEqualTo(2);                                          // her answer + her memory extraction

        eraseHer();

        assertThat(repo.messages).noneMatch(m -> m.id().equals(reply.id()));             // ...but hers: deleted
        assertThat(lineage.liveCopies(meena, "chat.transcripts")).extracting(p -> p.locator())
                .doesNotContain("msg:" + reply.id());
        assertThat(Files.readAllLines(traces.file())).noneMatch(l -> l.contains("\"customer\":\"cust-priya\""));
    }

    @Test
    void runningEveryStepAgainChangesNothing() throws Exception {
        eraseHer();
        String once = everythingTheCompanyHolds();

        for (StoreEraser eraser : inOrder()) {
            if (eraser instanceof ShadowAdopter) {
                continue;     // needs her key to hunt, which is gone: the planner never runs it after a shred
            }
            assertThat(eraser.erase(priya).alreadyDone()).as(eraser.step()).isTrue();
        }
        assertThat(everythingTheCompanyHolds()).isEqualTo(once);
    }

    // ---------------------------------------------------------------- helpers

    private void eraseHer() {
        for (StoreEraser eraser : inOrder()) {
            eraser.erase(priya);
        }
    }

    private List<StoreEraser> inOrder() {
        return erasers.stream().sorted(Comparator.comparingInt(StoreEraser::order)).toList();
    }

    private UUID point(String customerRef) {
        return vectors.findByPayload(COLLECTION, "customer_ref", customerRef, 1).getFirst().id();
    }

    private String chunkText(UUID point) {
        return String.valueOf(vectors.retrieve(COLLECTION, List.of(point)).getFirst().payload().get("text"));
    }

    private Map<UUID, String> chatOf(String customerRef) {
        return repo.messages.stream().filter(m -> m.customerRef().equals(customerRef))
                .collect(Collectors.toMap(ChatMessage::id, ChatMessage::content));
    }

    private String customerMessage(String customerRef) {
        return repo.messages.stream().filter(m -> m.customerRef().equals(customerRef) && m.role().equals("customer"))
                .findFirst().orElseThrow().content();
    }

    private String everythingTheCompanyHolds() throws Exception {
        StringBuilder all = new StringBuilder();
        repo.messages.forEach(m -> all.append(m.content()).append('\n'));
        repo.memory.forEach(f -> all.append(f.fact()).append('\n'));
        repo.summaries.forEach(x -> all.append(x.content()).append('\n'));
        all.append(String.join("\n", repo.cacheTexts(repo.cacheKeys()).values())).append('\n');
        vectors.scroll(COLLECTION, 100).forEach(h -> all.append(h.payload().get("text")).append('\n'));
        all.append(Files.exists(traces.file()) ? Files.readString(traces.file()) : "");
        return all.toString();
    }
}
