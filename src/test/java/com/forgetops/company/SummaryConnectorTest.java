package com.forgetops.company;

import com.forgetops.ai.TraceLog;
import com.forgetops.company.CompanyConnectors.SummaryConnector;
import com.forgetops.company.CompanyModel.Summary;
import com.forgetops.keyvault.InMemoryKeyVault;
import com.forgetops.lineage.LineageService;
import com.forgetops.subject.SubjectService;
import com.forgetops.testsupport.AiFakes.FakeChatModel;
import com.forgetops.testsupport.AiFakes.FakeCompanyRepository;
import com.forgetops.testsupport.Fakes.FakePassportRepository;
import com.forgetops.testsupport.Fakes.FakeStoreRepository;
import com.forgetops.testsupport.Fakes.FakeSubjectRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.transaction.support.TransactionOperations;

import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** Summaries are edited line by line: her lines go, everyone else's lines keep every byte. */
class SummaryConnectorTest {

    private static final String PRIYA_LINE = "- Priya Sharma (Indore): blue kurta in the wrong size, call her on 98765 43210.";
    private static final String RAHUL_LINE = "- Rahul Verma (Pune): refund for order 4521 is late; Priya Sharma recommended us.";
    private static final String ANJALI_LINE = "- Anjali (Bhopal): kurta in the wrong size, wants an exchange.";

    @TempDir
    Path tmp;

    private FakeCompanyRepository repo;
    private SummaryConnector connector;

    @BeforeEach
    void setUp() {
        FakeSubjectRepository subjects = new FakeSubjectRepository();
        FakeStoreRepository stores = new FakeStoreRepository();
        LineageService lineage = new LineageService(new FakePassportRepository(stores), stores, subjects);
        SubjectService subjectService = new SubjectService(subjects, new InMemoryKeyVault(), lineage);
        ForgetOpsClient forgetOps = new InProcessForgetOpsClient(subjects, subjectService, lineage);
        repo = new FakeCompanyRepository();
        TraceLog traces = new TraceLog(tmp.resolve("t.jsonl"));
        connector = new SummaryConnector(repo, new SummaryService(new FakeChatModel(), repo, traces, forgetOps),
                forgetOps, TransactionOperations.withoutTransaction());
    }

    @Test
    void herLineGoesAndTheOthersAreUntouchedExceptWhereTheyNameHer() {
        UUID id = summary(String.join("\n", PRIYA_LINE, RAHUL_LINE, ANJALI_LINE),
                List.of("cust-priya", "cust-rahul", "cust-anjali"));

        int changed = connector.excise(List.of("summary:" + id), "cust-priya", List.of("Priya Sharma", "98765 43210"));

        assertThat(changed).isEqualTo(1);
        Summary after = repo.findSummary(id).orElseThrow();                 // same row, edited in place
        assertThat(after.lines()).containsExactly(
                "- Rahul Verma (Pune): refund for order 4521 is late; [forgotten] recommended us.",
                ANJALI_LINE);                                                 // byte-for-byte
        assertThat(after.lineOwners()).containsExactly("cust-rahul", "cust-anjali");
    }

    @Test
    void editingTwiceChangesNothingTheSecondTime() {
        UUID id = summary(String.join("\n", PRIYA_LINE, ANJALI_LINE), List.of("cust-priya", "cust-anjali"));
        connector.excise(List.of("summary:" + id), "cust-priya", List.of("Priya Sharma"));
        String once = repo.findSummary(id).orElseThrow().content();

        int again = connector.excise(List.of("summary:" + id), "cust-priya", List.of("Priya Sharma"));

        assertThat(again).isZero();
        assertThat(repo.findSummary(id).orElseThrow().content()).isEqualTo(once);
    }

    @Test
    void aLineWhoseOwnerIsUnknownIsOnlyRedacted() {
        UUID id = summary(String.join("\n", "- Two customers from Indore wrote in; Priya Sharma twice.", ANJALI_LINE),
                List.of("", "cust-anjali"));

        connector.excise(List.of("summary:" + id), "cust-priya", List.of("Priya Sharma"));

        assertThat(repo.findSummary(id).orElseThrow().lines())
                .containsExactly("- Two customers from Indore wrote in; [forgotten] twice.", ANJALI_LINE);
    }

    @Test
    void anOldSummaryWithoutOwnersCanOnlyBeRebuilt() {
        repo.insertMessage(new CompanyModel.ChatMessage(UUID.randomUUID(), "c1", "cust-anjali", "customer",
                "Anjali from Bhopal, wrong size kurta.", List.of(), null));
        UUID id = summary("Priya and Anjali both had sizing problems today.", List.of());

        connector.excise(List.of("summary:" + id), "cust-priya", List.of("Priya"));

        assertThat(repo.findSummary(id)).isEmpty();                          // replaced...
        assertThat(repo.summaries).hasSize(1);                               // ...by a rebuilt one, with owners
        assertThat(repo.summaries.get(0).lineOwners()).containsExactly("cust-anjali");
    }

    @Test
    void theIdsTheModelWritesAreMatchedToRealCustomersOrLeftUnknown() {
        Set<String> customers = Set.of("cust-priya-17", "cust-rahul-17", "cust-priyanka-17");

        assertThat(SummaryService.owner("cust-rahul-17", customers)).isEqualTo("cust-rahul-17");
        assertThat(SummaryService.owner("[cust-rahul-17]", customers)).isEqualTo("cust-rahul-17");
        assertThat(SummaryService.owner("cust-rahul", customers)).isEqualTo("cust-rahul-17");
        assertThat(SummaryService.owner("cust-priya", customers)).isEmpty();   // Priya or Priyanka? Don't guess.
        assertThat(SummaryService.owner("Meena", customers)).isEmpty();
    }

    @Test
    void aSummaryIsWrittenOneLinePerCustomerWithItsOwner() {
        List<String> lines = new java.util.ArrayList<>();
        List<String> owners = new java.util.ArrayList<>();

        SummaryService.parse("{\"lines\": [{\"customer\": \"cust-a\", \"text\": \"A: late\\nrefund\"},"
                + " {\"customer\": \"cust-b\", \"text\": \"B: wrong size\"}]}", Set.of("cust-a", "cust-b"), lines, owners);

        assertThat(lines).containsExactly("- A: late refund", "- B: wrong size");    // a line break would shift owners
        assertThat(owners).containsExactly("cust-a", "cust-b");
    }

    @Test
    void summaryLinesAreMachineWritten() {
        assertThat(connector.machineWritten()).isTrue();
    }

    private UUID summary(String content, List<String> owners) {
        UUID id = UUID.randomUUID();
        repo.insertSummary(new Summary(id, "2026-12-22", content, owners, List.of(), null));
        return id;
    }
}
