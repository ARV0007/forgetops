package com.forgetops.company;

import com.forgetops.ai.AiConfig.CompanyProperties;
import com.forgetops.ai.TraceLog;
import com.forgetops.company.SupportAgent.ChatTurn;
import com.forgetops.keyvault.InMemoryKeyVault;
import com.forgetops.lineage.LineageService;
import com.forgetops.lineage.LineageViews.Occupant;
import com.forgetops.lineage.LineageViews.SubjectLineage;
import com.forgetops.subject.SubjectService;
import com.forgetops.testsupport.AiFakes.FakeChatModel;
import com.forgetops.testsupport.AiFakes.FakeCompanyRepository;
import com.forgetops.testsupport.AiFakes.FakeEmbeddingModel;
import com.forgetops.testsupport.AiFakes.InMemoryVectorStore;
import com.forgetops.testsupport.Fakes.FakePassportRepository;
import com.forgetops.testsupport.Fakes.FakeStoreRepository;
import com.forgetops.testsupport.Fakes.FakeSubjectRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

import static com.forgetops.company.CompanyModel.STORE_CACHE;
import static com.forgetops.company.CompanyModel.STORE_CHAT;
import static com.forgetops.company.CompanyModel.STORE_CHUNKS;
import static com.forgetops.company.CompanyModel.STORE_MEMORY;
import static com.forgetops.company.CompanyModel.STORE_SUMMARIES;
import static com.forgetops.company.CompanyModel.STORE_TRACES;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * The support agent is ordinary; the point of these tests is that ForgetOps sees
 * every copy it makes, including the sneaky ones (retrieval and caching across customers).
 */
class SupportAgentTest {

    private static final String PRIYA = "cust-priya";
    private static final String RAHUL = "cust-rahul";
    private static final String ANJALI = "cust-anjali";

    private static final String PRIYA_MSG = "Hi, I am Priya Sharma. My blue kurta arrived in the wrong size. "
            + "Please call me on +91 98765 43210 in the evening. I live at 12 MG Road, Indore.";

    @TempDir
    Path tmp;

    private FakeSubjectRepository subjects;
    private LineageService lineage;
    private FakeChatModel chat;
    private FakeCompanyRepository repo;
    private TraceLog traces;
    private SupportAgent agent;
    private SummaryService summaries;

    @BeforeEach
    void setUp() {
        subjects = new FakeSubjectRepository();
        FakeStoreRepository stores = new FakeStoreRepository();
        lineage = new LineageService(new FakePassportRepository(stores), stores, subjects);
        SubjectService subjectService = new SubjectService(subjects, new InMemoryKeyVault(), lineage);
        ForgetOpsClient client = new InProcessForgetOpsClient(subjects, subjectService, lineage);

        chat = new FakeChatModel();
        repo = new FakeCompanyRepository();
        traces = new TraceLog(tmp.resolve("traces.jsonl"));
        agent = new SupportAgent(chat, new FakeEmbeddingModel(), new InMemoryVectorStore(), repo, traces, client,
                new CompanyProperties("unused", 3));
        summaries = new SummaryService(chat, repo, traces, client);
    }

    @Test
    void oneMessageSpreadsPriyaIntoFiveStores() {
        agent.handle(PRIYA, null, PRIYA_MSG);

        SubjectLineage map = lineage.lineage(subjectId(PRIYA));
        assertThat(map.copiesByStore()).containsOnlyKeys(STORE_CHAT, STORE_CHUNKS, STORE_TRACES, STORE_CACHE, STORE_MEMORY);
        assertThat(map.copiesByStore().get(STORE_CHAT)).hasSize(2);     // her message + the agent's reply
        assertThat(map.copiesByStore().get(STORE_TRACES)).hasSize(2);   // answer call + memory extraction call
        assertThat(map.copiesByStore().get(STORE_MEMORY)).hasSize(2);   // "evening calls", "lives in Indore"
        assertThat(map.totalCopies()).isEqualTo(8);
    }

    @Test
    void anjalisReplyCarriesPriyaBecausePriyasMessageWasRetrievedIntoThePrompt() {
        agent.handle(PRIYA, null, PRIYA_MSG);

        ChatTurn anjali = agent.handle(ANJALI, null, "Hi, my kurta also arrived in the wrong size. What should I do?");

        assertThat(anjali.retrievedFromCustomers()).contains(PRIYA);
        assertThat(chat.lastSystemPrompt()).contains("12 MG Road");      // the leak, in plain sight
        assertThat(occupants(STORE_CHAT, "msg:" + anjali.replyMessageId())).containsExactlyInAnyOrder(ANJALI, PRIYA);
    }

    @Test
    void aCachedAnswerReusedForAnotherCustomerStillCarriesTheOriginalAsker() {
        agent.handle(PRIYA, null, "What is your return policy?");

        ChatTurn anjali = agent.handle(ANJALI, null, "what is your   return policy");

        assertThat(anjali.fromCache()).isTrue();
        assertThat(occupants(STORE_CHAT, "msg:" + anjali.replyMessageId())).contains(PRIYA, ANJALI);
    }

    @Test
    void memoryFactsOnlyEverCarryTheirOwnCustomer() {
        agent.handle(PRIYA, null, PRIYA_MSG);
        agent.handle(RAHUL, null, "Hello, this is Rahul from Pune. My refund for order 4521 has not arrived.");

        assertThat(repo.findMemory(RAHUL)).isNotEmpty().allSatisfy(fact ->
                assertThat(occupants(STORE_MEMORY, "fact:" + fact.id())).containsExactly(RAHUL));
    }

    @Test
    void theDailySummaryGetsOnePassportPerCustomer() {
        agent.handle(PRIYA, null, PRIYA_MSG);
        agent.handle(RAHUL, null, "Hello, this is Rahul from Pune. My refund for order 4521 has not arrived.");

        SummaryService.SummaryResult result = summaries.run("2026-12-21");

        assertThat(result.customersIncluded()).isEqualTo(2);
        assertThat(occupants(STORE_SUMMARIES, "summary:" + result.summaryId())).containsExactlyInAnyOrder(PRIYA, RAHUL);
    }

    @Test
    void traceLogsHoldPersonalDataInPlainText() throws Exception {
        agent.handle(PRIYA, null, PRIYA_MSG);

        assertThat(Files.readString(traces.file())).contains("12 MG Road, Indore").contains("+91 98765 43210");
        assertThat(traces.countLines()).isEqualTo(2);
    }

    @Test
    void questionKeyIgnoresCaseSpacingAndTrailingPunctuation() {
        assertThat(SupportAgent.questionKey("What is your return policy?"))
                .isEqualTo(SupportAgent.questionKey("  what is your   RETURN policy  "));
    }

    private UUID subjectId(String ref) {
        return subjects.findByExternalRef(ref).orElseThrow().id();
    }

    private List<String> occupants(String store, String locator) {
        return lineage.occupants(store, locator).subjects().stream().map(Occupant::externalRef).toList();
    }
}
