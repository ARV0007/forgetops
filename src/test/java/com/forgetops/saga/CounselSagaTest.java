package com.forgetops.saga;

import com.forgetops.ai.AiConfig.CompanyProperties;
import com.forgetops.ai.TraceLog;
import com.forgetops.cartographer.Cartographer;
import com.forgetops.cartographer.Classifier;
import com.forgetops.cartographer.VectorScanner;
import com.forgetops.company.BillingService;
import com.forgetops.company.CompanyConnectors.CacheConnector;
import com.forgetops.company.CompanyConnectors.ChatConnector;
import com.forgetops.company.CompanyConnectors.InvoiceConnector;
import com.forgetops.company.CompanyConnectors.MarketingConnector;
import com.forgetops.company.CompanyConnectors.MemoryConnector;
import com.forgetops.company.CompanyConnectors.SummaryConnector;
import com.forgetops.company.CompanyConnectors.TraceConnector;
import com.forgetops.company.ForgetOpsClient;
import com.forgetops.company.InProcessForgetOpsClient;
import com.forgetops.company.MarketingService;
import com.forgetops.company.SummaryService;
import com.forgetops.company.SupportAgent;
import com.forgetops.counsel.Counsel;
import com.forgetops.counsel.CounselModel.CopyGroup;
import com.forgetops.counsel.CounselModel.Decision;
import com.forgetops.counsel.CounselModel.GroupDecision;
import com.forgetops.counsel.CounselModel.LegalHold;
import com.forgetops.counsel.CounselModel.RequestKind;
import com.forgetops.counsel.CounselModel.RetentionClock;
import com.forgetops.counsel.LegalHoldService;
import com.forgetops.counsel.PolicyEngine;
import com.forgetops.erasure.VectorErasureService;
import com.forgetops.keyvault.InMemoryKeyVault;
import com.forgetops.lineage.LineageModel.PassportStatus;
import com.forgetops.lineage.LineageService;
import com.forgetops.saga.ErasureModel.ErasurePlan;
import com.forgetops.saga.ErasureModel.ErasureRequest;
import com.forgetops.saga.ErasureModel.ErasureState;
import com.forgetops.saga.ErasureModel.ErasureStatus;
import com.forgetops.saga.ErasureModel.PlannedStep;
import com.forgetops.saga.ErasureModel.Retained;
import com.forgetops.saga.ErasureModel.RetentionStatus;
import com.forgetops.saga.ErasureModel.StepResult;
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
import com.forgetops.testsupport.Fakes;
import com.forgetops.testsupport.Fakes.FakeLegalHoldRepository;
import com.forgetops.testsupport.Fakes.FakePassportRepository;
import com.forgetops.testsupport.Fakes.FakeStoreRepository;
import com.forgetops.testsupport.Fakes.FakeSubjectRepository;
import io.temporal.client.WorkflowClient;
import io.temporal.client.WorkflowOptions;
import io.temporal.client.WorkflowStub;
import io.temporal.testing.TestWorkflowEnvironment;
import io.temporal.worker.Worker;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.transaction.support.TransactionOperations;

import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.fail;

/**
 * Day 10 end to end, with the real planner, Counsel, erasers and both workflows on Temporal's in-memory
 * server. Counsel reads the time from the test server's clock, so skipping 8 years of workflow time
 * also moves "today" for the policy.
 */
class CounselSagaTest {

    private static final String QUEUE = "counsel-saga-test";
    private static final String PEPPER = "test-pepper-0123456789";
    private static final String PRIYA_MSG =
            "Hi, I am Priya Sharma. Call me on +91 98765 43210 in the evening. I live at 12 MG Road, Indore.";

    @TempDir
    Path tmp;

    private TestWorkflowEnvironment env;
    private WorkflowClient client;
    private FakeCompanyRepository repo;
    private SubjectService subjectService;
    private LineageService lineage;
    private InMemoryKeyVault keyVault;
    private MarketingService marketing;
    private LegalHoldService holds;
    private final List<Object> events = new ArrayList<>();
    private UUID priya;
    private UUID rahul;

    private final com.forgetops.testsupport.Fakes.FakeCertificateRepository certificates =
            new com.forgetops.testsupport.Fakes.FakeCertificateRepository();

    @BeforeEach
    void setUp() {
        env = TestWorkflowEnvironment.newInstance();
        FakeSubjectRepository subjects = new FakeSubjectRepository();
        FakeStoreRepository stores = new FakeStoreRepository();
        lineage = new LineageService(new FakePassportRepository(stores), stores, subjects);
        keyVault = new InMemoryKeyVault();
        subjectService = new SubjectService(subjects, keyVault, lineage);
        ForgetOpsClient forgetOps = new InProcessForgetOpsClient(subjects, subjectService, lineage);
        InMemoryVectorStore vectors = new InMemoryVectorStore();
        repo = new FakeCompanyRepository();
        TraceLog traces = new TraceLog(tmp.resolve("t.jsonl"));
        FakeChatModel chat = new FakeChatModel();
        SupportAgent agent = new SupportAgent(chat, new FakeEmbeddingModel(), vectors, repo, traces, forgetOps,
                new CompanyProperties("unused", 3));
        SummaryService summaries = new SummaryService(chat, repo, traces, forgetOps);
        BillingService billing = new BillingService(repo, forgetOps);
        marketing = new MarketingService(repo, forgetOps, PEPPER);

        agent.handle("cust-priya", null, PRIYA_MSG);
        agent.handle("cust-rahul", null, "Hello, this is Rahul from Pune. Where is my refund?");
        priya = subjects.findByExternalRef("cust-priya").orElseThrow().id();
        rahul = subjects.findByExternalRef("cust-rahul").orElseThrow().id();
        subjectService.addRecord(priya, "phone", "+91 98765 43210", "delivery");
        billing.issue("cust-priya", "ORD-7731", "Priya Sharma", 129_900);
        marketing.enrol("cust-priya", "whatsapp", "+91 98765 43210", "festive-offers");
        marketing.enrol("cust-priya", "email", "priya.s@example.com", "festive-offers");
        marketing.enrol("cust-rahul", "whatsapp", "+91 90000 11111", "festive-offers");

        List<CopyConnector> connectors = List.of(
                new ChatConnector(repo), new MemoryConnector(repo), new CacheConnector(repo),
                new TraceConnector(traces), new InvoiceConnector(repo), new MarketingConnector(repo, marketing),
                new SummaryConnector(repo, summaries, forgetOps, TransactionOperations.withoutTransaction()));
        NeedleFinder needles = new NeedleFinder(subjectService, lineage, connectors);
        SurgeonConfig surgeon = new SurgeonConfig();
        List<StoreEraser> erasers = List.of(
                new KeyShredEraser(subjectService),
                new VectorPurgeEraser(new VectorErasureService(vectors, lineage, new FakeEmbeddingModel()), needles),
                surgeon.scrubTraces(connectors, lineage, needles),
                surgeon.dropCache(connectors, lineage, needles),
                surgeon.forgetMemory(connectors, lineage, needles),
                surgeon.restrictMarketing(connectors, lineage),
                surgeon.deleteMarketing(connectors, lineage, needles),
                surgeon.eraseChat(connectors, lineage, needles),
                surgeon.deleteInvoices(connectors, lineage, needles),
                surgeon.editSummaries(connectors, lineage, needles));
        List<CopyScanner> scanners = new ArrayList<>(connectors);
        scanners.add(new VectorScanner(vectors));
        Cartographer cartographer = new Cartographer(needles, scanners, new InMemoryLocationSource(),
                new Classifier(chat), new InMemoryDiscoveredLocations(), lineage, stores);

        holds = new LegalHoldService(new FakeLegalHoldRepository(), subjectService, stores, events::add);
        Counsel counsel = new Counsel(Fakes.policy(), lineage, holds, new TestServerClock(env, ZoneOffset.UTC));
        ErasurePlanner planner = new ErasurePlanner(lineage, stores, subjectService, keyVault, erasers, cartographer, counsel);

        Worker worker = env.newWorker(QUEUE);
        worker.registerWorkflowImplementationTypes(ErasureWorkflowImpl.class, RetentionWorkflowImpl.class);
        // no ARM_ADVERSARY step in these plans, so the Adversary (null) is never asked
        ErasureActivitiesImpl activities = new ErasureActivitiesImpl(planner, null, new com.forgetops.score.ForgetScoreService(
                new com.forgetops.testsupport.Fakes.FakeAttackRepository(), lineage, certificates),
                new com.forgetops.notary.Notary(new com.forgetops.notary.InMemoryNotarySigner(),
                        new com.forgetops.testsupport.Fakes.FakeNotaryRepository(), certificates),
                com.forgetops.events.LineageCatchUp.off(), erasers, "");
        worker.registerActivitiesImplementations(activities);
        env.newWorker(ErasureWorkflowImpl.planQueue(QUEUE)).registerActivitiesImplementations(activities);
        env.start();
        client = env.getWorkflowClient();
    }

    @AfterEach
    void tearDown() {
        env.close();
    }

    @Test
    void stoppingMarketingDeletesOnlyMarketingAndSheIsNeverAddedAgain() {
        String chatBefore = priyasChat();
        ErasureWorkflow workflow = start(RequestKind.WITHDRAW_PURPOSES, List.of("marketing"));
        ErasurePlan plan = waitFor(workflow, ErasureState.AWAITING_APPROVAL).plan();

        assertThat(plan.steps()).extracting(PlannedStep::step).containsExactly("RESTRICT_MARKETING", "DELETE_MARKETING");
        assertThat(plan.gaps()).isEmpty();
        assertThat(plan.retained()).isEmpty();
        assertThat(plan.policySha256()).isEqualTo(Fakes.policy().sha256());
        assertThat(decision(plan, "marketing.audience").ruleId()).isEqualTo("MARKETING-OBJECTION");
        assertThat(decision(plan, "chat.transcripts").decision()).isEqualTo(Decision.KEEP);
        assertThat(decision(plan, "billing.invoices").decision()).isEqualTo(Decision.KEEP);

        workflow.approve("dpo-meera");
        ErasureStatus result = result(workflow);

        assertThat(result.state()).isEqualTo(ErasureState.COMPLETED);
        assertThat(result.verification().liveCopies()).isZero();
        assertThat(result.verification().keyRequired()).isFalse();
        assertThat(result.verification().keptCopies()).isPositive();
        // Her marketing contacts are gone; Rahul's is not; the "no" is remembered as fingerprints only.
        assertThat(repo.contacts).extracting(c -> c.customerRef()).containsExactly("cust-rahul");
        assertThat(repo.suppressed).hasSize(2);
        assertThat(String.join(" ", repo.suppressed.keySet())).doesNotContain("98765", "priya");
        // Everything else is exactly as it was: chat, invoice, key.
        assertThat(priyasChat()).isEqualTo(chatBefore);
        assertThat(repo.invoices).hasSize(1);
        assertThat(keyVault.keyExists(subjectService.get(priya).keyName())).isTrue();
        // A re-imported list (same number, other formatting) can't bring her back.
        assertThatThrownBy(() -> marketing.enrol("cust-priya", "whatsapp", "+91-98765 43210", "new-year"))
                .isInstanceOf(MarketingService.Suppressed.class);
        assertThat(marketing.recipients("festive-offers")).extracting(c -> c.customerRef()).containsExactly("cust-rahul");
    }

    @Test
    void forgetMeKeepsTheInvoiceAndATimerErasesItWhenTheLawAllows() {
        ErasureWorkflow workflow = start(RequestKind.ERASE_ALL, List.of());
        ErasurePlan plan = waitFor(workflow, ErasureState.AWAITING_APPROVAL).plan();

        assertThat(plan.steps()).extracting(PlannedStep::step).containsExactly(
                "SCRUB_TRACES", "PURGE_VECTORS", "DROP_CACHE", "FORGET_MEMORY", "RESTRICT_MARKETING", "DELETE_MARKETING",
                "ERASE_CHAT", "SHRED_KEY");
        LocalDate until = expectedRetention();
        assertThat(plan.retained()).containsExactly(
                new Retained("billing.invoices", "billing", 1, "TAX-INVOICES", until.toString(), "DELETE_INVOICES"));

        workflow.approve("dpo-meera");
        ErasureStatus result = result(workflow);

        assertThat(result.state()).isEqualTo(ErasureState.COMPLETED_WITH_RETENTION);
        assertThat(result.verification().liveCopies()).isZero();
        assertThat(result.verification().keyDestroyed()).isTrue();
        assertThat(result.verification().keptByStore()).containsEntry("billing.invoices", 1);
        assertThat(result.retentionWorkflows()).containsExactly("retention-" + priya);
        assertThat(repo.invoices).hasSize(1);                    // kept: tax law
        assertThat(repo.messages).noneMatch(m -> m.customerRef().equals("cust-priya"));

        RetentionWorkflow timer = client.newWorkflowStub(RetentionWorkflow.class, "retention-" + priya);
        assertThat(timer.status().items().getFirst().state()).isEqualTo("WAITING_UNTIL");
        assertThat(timer.status().items().getFirst().wakesAt()).isEqualTo(PolicyEngine.endOf(until).toString());

        // Seven years later: waiting for the result lets the test server skip ahead to the timer.
        RetentionStatus done = WorkflowStub.fromTyped(timer).getResult(RetentionStatus.class);

        assertThat(done.items().getFirst().state()).isEqualTo("ERASED");
        assertThat(Instant.parse(done.finishedAt())).isAfter(PolicyEngine.endOf(until));
        assertThat(repo.invoices).isEmpty();
        assertThat(lineage.liveCopies(priya, "billing.invoices")).isEmpty();
    }

    @Test
    void aLegalHoldFreezesOneStoreTheRestRunsAndTheSagaFinishesWhenItIsReleased() {
        LegalHold hold = holds.place(priya, List.of("chat.transcripts"), "CC-2026-118",
                "Consumer complaint about a refund", "legal-asha");
        ErasureWorkflow workflow = start(RequestKind.ERASE_ALL, List.of());
        ErasurePlan plan = waitFor(workflow, ErasureState.AWAITING_APPROVAL).plan();

        assertThat(plan.deferredSteps()).extracting(PlannedStep::step).containsExactly("ERASE_CHAT", "SHRED_KEY");
        assertThat(plan.steps()).extracting(PlannedStep::step).doesNotContain("ERASE_CHAT", "SHRED_KEY")
                .contains("FORGET_MEMORY", "DELETE_MARKETING");
        assertThat(plan.held()).singleElement().satisfies(h -> assertThat(h.caseRef()).isEqualTo("CC-2026-118"));
        assertThat(decision(plan, "chat.transcripts").whenReleased()).isEqualTo(Decision.ERASE);

        workflow.approve("dpo-meera");
        ErasureStatus waiting = waitFor(workflow, ErasureState.WAITING_FOR_HOLDS);

        assertThat(waiting.waitingFor()).containsExactly("ERASE_CHAT", "SHRED_KEY");
        assertThat(repo.findMemory("cust-priya")).isEmpty();              // not held: erased now
        assertThat(repo.contacts).noneMatch(c -> c.customerRef().equals("cust-priya"));
        assertThat(priyasChat()).contains("98765 43210");                 // held: untouched
        assertThat(keyVault.keyExists(subjectService.get(priya).keyName())).isTrue();

        holds.release(hold.id(), "legal-asha");
        assertThat(events).contains(new LegalHoldService.HoldsChanged(priya));
        workflow.holdsChanged();                                           // what ErasureService does on that event
        ErasureStatus result = result(workflow);

        assertThat(result.state()).isEqualTo(ErasureState.COMPLETED_WITH_RETENTION);
        assertThat(result.waitingFor()).isEmpty();
        assertThat(result.steps()).extracting(StepResult::step).endsWith("ERASE_CHAT", "SHRED_KEY");
        assertThat(repo.messages).noneMatch(m -> m.customerRef().equals("cust-priya"));
        assertThat(keyVault.keyExists(subjectService.get(priya).keyName())).isFalse();
        assertThat(repo.messages).anyMatch(m -> m.customerRef().equals("cust-rahul"));
        assertThat(lineage.liveCopies(rahul, "chat.transcripts")).isNotEmpty();
    }

    @Test
    void aHoldPlacedDuringRetentionMakesTheTimerWaitInsteadOfDeleting() {
        ErasureWorkflow workflow = start(RequestKind.ERASE_ALL, List.of());
        waitFor(workflow, ErasureState.AWAITING_APPROVAL);
        workflow.approve("dpo-meera");
        assertThat(result(workflow).state()).isEqualTo(ErasureState.COMPLETED_WITH_RETENTION);

        // A tax audit starts in 2033: everything about her is frozen.
        LegalHold audit = holds.place(priya, List.of(), "GST-AUDIT-2033", "Tax audit", "legal-asha");
        Instant wakes = PolicyEngine.endOf(expectedRetention());
        env.sleep(Duration.between(Instant.ofEpochMilli(env.currentTimeMillis()), wakes).plusHours(2));

        RetentionWorkflow timer = client.newWorkflowStub(RetentionWorkflow.class, "retention-" + priya);
        assertThat(timer.status().items().getFirst().state()).isEqualTo("WAITING_FOR_HOLD");
        assertThat(repo.invoices).hasSize(1);

        holds.release(audit.id(), "legal-asha");
        timer.holdsChanged();
        RetentionStatus done = WorkflowStub.fromTyped(timer).getResult(RetentionStatus.class);

        assertThat(done.items().getFirst().state()).isEqualTo("ERASED");
        assertThat(repo.invoices).isEmpty();
        assertThat(lineage.lineage(priya).copiesByStore().get("billing.invoices"))
                .allMatch(p -> p.status() == PassportStatus.ERASED);
    }

    /** A hold preserves her contacts; it does not let the shop keep marketing to her. */
    @Test
    void underAHoldHerContactsAreKeptButNoCampaignReachesHer() {
        LegalHold dispute = holds.place(priya, List.of("marketing.audience"), "CC-9", "Campaign dispute", "legal-asha");
        ErasureWorkflow workflow = start(RequestKind.WITHDRAW_PURPOSES, List.of("marketing"));
        ErasurePlan plan = waitFor(workflow, ErasureState.AWAITING_APPROVAL).plan();

        assertThat(plan.steps()).extracting(PlannedStep::step).containsExactly("RESTRICT_MARKETING");
        assertThat(plan.deferredSteps()).extracting(PlannedStep::step).containsExactly("DELETE_MARKETING");

        workflow.approve("dpo-meera");
        waitFor(workflow, ErasureState.WAITING_FOR_HOLDS);

        assertThat(repo.contacts).filteredOn(c -> c.customerRef().equals("cust-priya")).hasSize(2);   // preserved
        assertThat(marketing.recipients("festive-offers")).extracting(c -> c.customerRef()).containsExactly("cust-rahul");

        holds.release(dispute.id(), "legal-asha");
        workflow.holdsChanged();
        assertThat(result(workflow).state()).isEqualTo(ErasureState.COMPLETED);
        assertThat(repo.contacts).noneMatch(c -> c.customerRef().equals("cust-priya"));
        assertThat(repo.suppressed).hasSize(2);                     // restricted once, not twice
    }

    @Test
    void anUnknownPurposeIsRefusedBeforeAnythingIsPlanned() {
        ErasureWorkflow workflow = start(RequestKind.WITHDRAW_PURPOSES, List.of("loyalty"));
        assertThatThrownBy(() -> result(workflow)).hasStackTraceContaining("Unknown purpose 'loyalty'");
        assertThat(repo.contacts).hasSize(3);
    }

    // ---------------------------------------------------------------- helpers

    private LocalDate expectedRetention() {
        Instant made = lineage.liveCopies(priya, "billing.invoices").getFirst().createdAt();
        return PolicyEngine.retainUntil(new CopyGroup("billing.invoices", "billing", 1, made), 72,
                RetentionClock.INDIAN_FY_ANNUAL_RETURN);
    }

    private static GroupDecision decision(ErasurePlan plan, String store) {
        return plan.decisions().stream().filter(d -> d.store().equals(store)).findFirst().orElseThrow();
    }

    private String priyasChat() {
        StringBuilder sb = new StringBuilder();
        repo.messages.stream().filter(m -> m.customerRef().equals("cust-priya")).forEach(m -> sb.append(m.content()).append('\n'));
        return sb.toString();
    }

    private ErasureWorkflow start(RequestKind kind, List<String> purposes) {
        ErasureWorkflow workflow = client.newWorkflowStub(ErasureWorkflow.class, WorkflowOptions.newBuilder()
                .setWorkflowId("erasure-" + priya)
                .setTaskQueue(QUEUE)
                .build());
        WorkflowClient.start(workflow::erase, new ErasureRequest(priya, "agent-ravi", "Customer asked", kind, purposes,
                Duration.ofDays(7).toSeconds(), 60, 30, 3));
        return workflow;
    }

    private static ErasureStatus result(ErasureWorkflow workflow) {
        return WorkflowStub.fromTyped(workflow).getResult(ErasureStatus.class);
    }

    private static ErasureStatus waitFor(ErasureWorkflow workflow, ErasureState state) {
        long deadline = System.nanoTime() + Duration.ofSeconds(20).toNanos();
        ErasureStatus last = null;
        while (System.nanoTime() < deadline) {
            try {
                last = workflow.status();
                if (last.state() == state) {
                    return last;
                }
            } catch (RuntimeException notReadyYet) {
                // first workflow task not done yet
            }
            try {
                Thread.sleep(50);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        return fail("Workflow never reached " + state + "; last status: " + last);
    }

    /** "Now" as the Temporal test server sees it, so skipped workflow time is also the policy's today. */
    static final class TestServerClock extends Clock {
        private final TestWorkflowEnvironment env;
        private final ZoneId zone;

        TestServerClock(TestWorkflowEnvironment env, ZoneId zone) {
            this.env = env;
            this.zone = zone;
        }

        @Override
        public ZoneId getZone() {
            return zone;
        }

        @Override
        public Clock withZone(ZoneId other) {
            return new TestServerClock(env, other);
        }

        @Override
        public Instant instant() {
            return Instant.ofEpochMilli(env.currentTimeMillis());
        }
    }
}
