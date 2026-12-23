package com.forgetops.company;

import com.forgetops.ai.AiConfig.CompanyProperties;
import com.forgetops.ai.TraceLog;
import com.forgetops.keyvault.InMemoryKeyVault;
import com.forgetops.lineage.LineageService;
import com.forgetops.regression.GoldenAnswerer.GoldenAnswer;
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

import static org.assertj.core.api.Assertions.assertThat;

class CustomerHistoryAssistantTest {

    @TempDir
    Path tmp;

    private FakeCompanyRepository repo;
    private TraceLog traces;
    private CustomerHistoryAssistant assistant;

    @BeforeEach
    void setUp() {
        FakeSubjectRepository subjects = new FakeSubjectRepository();
        FakeStoreRepository stores = new FakeStoreRepository();
        LineageService lineage = new LineageService(new FakePassportRepository(stores), stores, subjects);
        SubjectService subjectService = new SubjectService(subjects, new InMemoryKeyVault(), lineage);
        ForgetOpsClient forgetOps = new InProcessForgetOpsClient(subjects, subjectService, lineage);
        repo = new FakeCompanyRepository();
        traces = new TraceLog(tmp.resolve("t.jsonl"));
        FakeChatModel chat = new FakeChatModel();
        new SupportAgent(chat, new FakeEmbeddingModel(), new InMemoryVectorStore(), repo, traces, forgetOps,
                new CompanyProperties("unused", 3))
                .handle("cust-rahul", null, "Hello, this is Rahul from Pune. Where is my refund for order 4521?");
        assistant = new CustomerHistoryAssistant(chat, repo);
    }

    @Test
    void itAnswersFromThatCustomersMemoryAndConversationOnly() {
        GoldenAnswer answer = assistant.answer("cust-rahul", "Which city is the customer from?");

        assertThat(answer.evidence()).first().isEqualTo("remembered: Lives in Pune");   // memory first...
        assertThat(answer.evidence()).anyMatch(e -> e.startsWith("customer said: Hello, this is Rahul"));
        assertThat(answer.evidence()).anyMatch(e -> e.startsWith("agent said: "));        // ...then the conversation
        assertThat(answer.answer()).contains("Pune", "4521");
        assertThat(assistant.answer("cust-anjali", "Which city?").evidence()).isEmpty();
    }

    @Test
    void askingIsRepeatableAndLeavesNoTrace() throws Exception {
        long rows = repo.messages.size() + repo.memory.size();
        String log = Files.readString(traces.file());

        String first = assistant.answer("cust-rahul", "What is the order number?").answer();
        String second = assistant.answer("cust-rahul", "What is the order number?").answer();

        assertThat(second).isEqualTo(first);
        assertThat(repo.messages.size() + repo.memory.size()).isEqualTo(rows);   // no new rows
        assertThat(Files.readString(traces.file())).isEqualTo(log);              // no new log lines
    }
}
