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
import com.forgetops.company.ForgetOpsClient;
import com.forgetops.company.InProcessForgetOpsClient;
import com.forgetops.company.SummaryService;
import com.forgetops.company.SupportAgent;
import com.forgetops.keyvault.InMemoryKeyVault;
import com.forgetops.lineage.LineageModel.Passport;
import com.forgetops.lineage.LineageService;
import com.forgetops.subject.SubjectService;
import com.forgetops.surgeon.CopyConnector;
import com.forgetops.surgeon.CopyScanner;
import com.forgetops.surgeon.NeedleFinder;
import com.forgetops.testsupport.AiFakes.FakeChatModel;
import com.forgetops.testsupport.AiFakes.FakeCompanyRepository;
import com.forgetops.testsupport.AiFakes.FakeEmbeddingModel;
import com.forgetops.testsupport.AiFakes.InMemoryVectorStore;
import com.forgetops.testsupport.Fakes.FakePassportRepository;
import com.forgetops.testsupport.Fakes.FakeStoreRepository;
import com.forgetops.testsupport.Fakes.FakeSubjectRepository;
import com.forgetops.tracer.TracerModel.Action;
import com.forgetops.tracer.TracerModel.ApplyResult;
import com.forgetops.tracer.TracerModel.Finding;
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
    private UUID priya;
    private UUID rahulMessage;
    private UUID anjaliMessage;

    @BeforeEach
    void setUp() {
        FakeSubjectRepository subjects = new FakeSubjectRepository();
        stores = new FakeStoreRepository();
        lineage = new LineageService(new FakePassportRepository(stores), stores, subjects);
        subjectService = new SubjectService(subjects, new InMemoryKeyVault(), lineage);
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
        // The vector chunk can't be redacted yet (Day 9), so it is adopted and purged by its own step.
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

    // ---------------------------------------------------------------- helpers

    private Tracer tracer(ChatModel judge) {
        return new Tracer(subjectService, lineage, stores, needles, scanners, connectors, new FakeEmbeddingModel(),
                judge, 0.1, 20);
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
