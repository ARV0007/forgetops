package com.forgetops.saga;

import com.forgetops.ai.AiConfig.CompanyProperties;
import com.forgetops.ai.TraceLog;
import com.forgetops.cartographer.Cartographer;
import com.forgetops.cartographer.Classifier;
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
import com.forgetops.erasure.VectorErasureService;
import com.forgetops.keyvault.InMemoryKeyVault;
import com.forgetops.lineage.LineageModel.Passport;
import com.forgetops.lineage.LineageModel.PassportStatus;
import com.forgetops.lineage.LineageService;
import com.forgetops.lineage.LineageViews.Occupant;
import com.forgetops.counsel.CounselModel.RequestKind;
import com.forgetops.saga.ErasureModel.ErasurePlan;
import com.forgetops.saga.ErasureModel.RetentionCheck;
import com.forgetops.testsupport.Fakes;
import com.forgetops.saga.ErasureModel.ErasureRequest;
import com.forgetops.saga.ErasureModel.ErasureState;
import com.forgetops.saga.ErasureModel.ErasureStatus;
import com.forgetops.saga.ErasureModel.PlannedStep;
import com.forgetops.saga.ErasureModel.StepResult;
import com.forgetops.saga.ErasureModel.VerifyResult;
import com.forgetops.subject.SubjectService;
import com.forgetops.surgeon.CopyConnector;
import com.forgetops.surgeon.CopyScanner;
import com.forgetops.surgeon.NeedleFinder;
import com.forgetops.surgeon.SurgeonConfig;
import com.forgetops.subject.SubjectViews.RecordView;
import com.forgetops.testsupport.AiFakes.FakeChatModel;
import com.forgetops.testsupport.CartographerFakes.InMemoryDiscoveredLocations;
import com.forgetops.testsupport.CartographerFakes.InMemoryLocationSource;
import com.forgetops.testsupport.AiFakes.FakeCompanyRepository;
import com.forgetops.testsupport.AiFakes.FakeEmbeddingModel;
import com.forgetops.testsupport.AiFakes.InMemoryVectorStore;
import com.forgetops.testsupport.Fakes.FakePassportRepository;
import com.forgetops.testsupport.Fakes.FakeStoreRepository;
import com.forgetops.testsupport.Fakes.FakeSubjectRepository;
import io.temporal.activity.Activity;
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

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.fail;

/**
 * The whole saga with the REAL planner, erasers and activities, on the same fake company the
 * support-agent tests use (in-memory Qdrant, key vault and passports). No Docker needed.
 */
class ErasureSagaTest {

    private static final String QUEUE = "erasure-saga-test";
    private static final String CHUNKS = "qdrant.support_chunks";
    private static final String COLLECTION = "support_chunks";
    private static final String PRIYA_MSG =
            "Hi, I am Priya Sharma. Call me on +91 98765 43210 in the evening. I live at 12 MG Road, Indore.";

    @TempDir
    Path tmp;

    private TestWorkflowEnvironment env;
    private WorkflowClient client;
    private FakeSubjectRepository subjects;
    private InMemoryKeyVault keyVault;
    private SubjectService subjectService;
    private LineageService lineage;
    private InMemoryVectorStore vectors;
    private FakeCompanyRepository repo;
    private TraceLog traces;
    private List<StoreEraser> erasers;
    private ErasureActivitiesImpl realActivities;
    private UUID priya;
    private UUID rahul;
    private UUID anjali;

    private final com.forgetops.testsupport.Fakes.FakeCertificateRepository certificates =
            new com.forgetops.testsupport.Fakes.FakeCertificateRepository();

    @BeforeEach
    void setUp() {
        subjects = new FakeSubjectRepository();
        FakeStoreRepository stores = new FakeStoreRepository();
        lineage = new LineageService(new FakePassportRepository(stores), stores, subjects);
        keyVault = new InMemoryKeyVault();
        subjectService = new SubjectService(subjects, keyVault, lineage);
        ForgetOpsClient forgetOps = new InProcessForgetOpsClient(subjects, subjectService, lineage);
        vectors = new InMemoryVectorStore();
        repo = new FakeCompanyRepository();
        traces = new TraceLog(tmp.resolve("t.jsonl"));
        FakeChatModel chat = new FakeChatModel();
        SupportAgent agent = new SupportAgent(chat, new FakeEmbeddingModel(), vectors, repo, traces, forgetOps,
                new CompanyProperties("unused", 3));
        SummaryService summaries = new SummaryService(chat, repo, traces, forgetOps);

        agent.handle("cust-priya", null, PRIYA_MSG);
        agent.handle("cust-rahul", null, "Hello, this is Rahul from Pune. Where is my refund?");
        agent.handle("cust-anjali", null, "Anjali from Bhopal here, my kurta came in the wrong size.");
        new CompanyBackupService(vectors, forgetOps).backupVectors();
        summaries.run("2026-12-22");
        priya = subjects.findByExternalRef("cust-priya").orElseThrow().id();
        rahul = subjects.findByExternalRef("cust-rahul").orElseThrow().id();
        anjali = subjects.findByExternalRef("cust-anjali").orElseThrow().id();
        subjectService.addRecord(priya, "name", "Priya Sharma", "delivery");
        subjectService.addRecord(priya, "phone", "+91 98765 43210", "delivery");
        subjectService.addRecord(rahul, "phone", "+91 90000 11111", "delivery");

        List<CopyConnector> connectors = List.of(
                new ChatConnector(repo), new MemoryConnector(repo), new CacheConnector(repo),
                new TraceConnector(traces),
                new SummaryConnector(repo, summaries, forgetOps, TransactionOperations.withoutTransaction()));
        NeedleFinder needles = new NeedleFinder(subjectService, lineage, connectors);
        SurgeonConfig surgeon = new SurgeonConfig();
        erasers = List.of(
                new KeyShredEraser(subjectService),                                    // listed first on purpose:
                new VectorPurgeEraser(new VectorErasureService(vectors, lineage, new FakeEmbeddingModel()), needles),
                surgeon.eraseChat(connectors, lineage, needles),                       // the planner sorts by order
                surgeon.scrubTraces(connectors, lineage, needles),
                surgeon.dropCache(connectors, lineage, needles),
                surgeon.forgetMemory(connectors, lineage, needles),
                surgeon.editSummaries(connectors, lineage, needles));
        List<CopyScanner> scanners = new ArrayList<>(connectors);
        scanners.add(new VectorScanner(vectors));
        Cartographer cartographer = new Cartographer(needles, scanners, new InMemoryLocationSource(),
                new Classifier(chat), new InMemoryDiscoveredLocations(), lineage, stores);
        ErasurePlanner planner = new ErasurePlanner(lineage, stores, subjectService, keyVault, erasers, cartographer,
                Fakes.counsel(lineage, subjectService, stores));
        // no ARM_ADVERSARY step in these plans, so the Adversary (null) is never asked
        realActivities = new ErasureActivitiesImpl(planner, null, new com.forgetops.score.ForgetScoreService(
                new com.forgetops.testsupport.Fakes.FakeAttackRepository(), lineage, certificates),
                new com.forgetops.notary.Notary(new com.forgetops.notary.InMemoryNotarySigner(),
                        new com.forgetops.testsupport.Fakes.FakeNotaryRepository(), certificates),
                com.forgetops.events.LineageCatchUp.off(), erasers, "");
    }

    @AfterEach
    void tearDown() {
        if (env != null) {
            env.close();
        }
    }

    @Test
    void thePlanCoversEveryStoreInTheRightOrderAndTouchesNothing() {
        ErasureWorkflow workflow = startWorker(realActivities);
        ErasurePlan plan = waitFor(workflow, ErasureState.AWAITING_APPROVAL).plan();

        assertThat(plan.steps()).extracting(PlannedStep::step).containsExactly(
                "SCRUB_TRACES", "PURGE_VECTORS", "DROP_CACHE", "FORGET_MEMORY", "ERASE_CHAT",
                "EDIT_SUMMARIES", "SHRED_KEY");
        assertThat(plan.gaps()).isEmpty();
        // A dry run really is dry: her data is all still there.
        assertThat(lineage.liveCopies(priya, CHUNKS)).hasSize(1);
        assertThat(keyVault.keyExists(subjectService.get(priya).keyName())).isTrue();
        assertThat(subjectService.readRecords(priya)).allMatch(RecordView::readable);
        assertThat(everythingTheCompanyHolds()).contains("98765 43210", "12 MG Road");
    }

    @Test
    void anApprovedSagaErasesHerFromEveryStoreAndLeavesTheOthersIntact() throws Exception {
        ErasureWorkflow workflow = startWorker(realActivities);
        waitFor(workflow, ErasureState.AWAITING_APPROVAL);
        // Rahul is in 3 chat copies: his message, the reply to him, AND the reply to Anjali
        // (her question pulled his message in as context). None of them may change status.
        List<Passport> rahulChatBefore = lineage.liveCopies(rahul, "chat.transcripts");
        UUID summaryId = repo.summaries.get(0).id();
        List<String> summaryLinesBefore = repo.summaries.get(0).lines();

        workflow.approve("dpo-meera");
        ErasureStatus result = WorkflowStub.fromTyped(workflow).getResult(ErasureStatus.class);

        // Every passport agrees: nothing of hers is LIVE anywhere, and the key is gone.
        assertThat(result.state()).isEqualTo(ErasureState.COMPLETED);
        assertThat(result.verification().liveCopies()).isZero();
        assertThat(result.verification().keyDestroyed()).isTrue();
        // And the physical truth agrees with the passports.
        assertThat(everythingTheCompanyHolds()).doesNotContainIgnoringCase(
                "98765 43210", "12 MG Road", "Priya", "Sharma", "cust-priya");
        assertThat(vectors.findByPayload(COLLECTION, "customer_ref", "cust-priya", 10)).isEmpty();
        assertThat(subjectService.readRecords(priya)).noneMatch(RecordView::readable);

        // Rahul and Anjali keep their conversations (their replies were edited, not deleted)...
        assertThat(repo.messages).filteredOn(m -> m.customerRef().equals("cust-rahul")).hasSize(2);
        assertThat(repo.messages).filteredOn(m -> m.customerRef().equals("cust-anjali")).hasSize(2);
        assertThat(lineage.liveCopies(rahul, "chat.transcripts")).hasSize(3).isEqualTo(rahulChatBefore);
        assertThat(repo.findMemory("cust-rahul")).extracting(MemoryFact::fact).contains("Lives in Pune");
        assertThat(vectors.findByPayload(COLLECTION, "customer_ref", "cust-rahul", 10)).hasSize(1);
        assertThat(keyVault.keyExists(subjectService.get(rahul).keyName())).isTrue();
        // ...and the daily summary was EDITED, not rewritten: same row, her line gone, their lines byte-for-byte.
        assertThat(repo.summaries).hasSize(1);
        assertThat(repo.summaries.get(0).id()).isEqualTo(summaryId);
        assertThat(repo.summaries.get(0).lines()).containsExactlyElementsOf(
                summaryLinesBefore.stream().filter(line -> !line.startsWith("- cust-priya:")).toList());
        assertThat(repo.summaries.get(0).lineOwners()).containsExactly("cust-rahul", "cust-anjali");
        assertThat(lineage.occupants("agent.summaries", "summary:" + summaryId).subjects())
                .filteredOn(o -> o.status() == PassportStatus.LIVE)
                .extracting(Occupant::subjectId).containsExactlyInAnyOrder(rahul, anjali);
        // Every cached answer her data shaped is gone (they refill on the next question).
        assertThat(repo.cacheSize()).isZero();
    }

    /**
     * The kill test in miniature: attempt 1 does the purge, then "dies" before Temporal hears
     * about it. Temporal runs the step again; the second run must notice and do nothing.
     */
    @Test
    void aStepThatDiesAfterDoingItsWorkIsRetriedAndTheRetryIsHarmless() {
        ErasureWorkflow workflow = startWorker(new DiesAfterWork(realActivities, "PURGE_VECTORS"));
        waitFor(workflow, ErasureState.AWAITING_APPROVAL);

        workflow.approve("dpo-meera");
        ErasureStatus result = WorkflowStub.fromTyped(workflow).getResult(ErasureStatus.class);

        StepResult purge = result.steps().stream().filter(st -> st.step().equals("PURGE_VECTORS")).findFirst().orElseThrow();
        assertThat(purge.attempt()).isEqualTo(2);            // Temporal retried it...
        assertThat(purge.alreadyDone()).isTrue();             // ...and the retry found nothing left to do
        // Purged ONCE: snapshot-1 was replaced by snapshot-2. A second purge would have made snapshot-3.
        assertThat(vectors.listSnapshots(COLLECTION)).containsExactly("support_chunks-snapshot-2");
        assertThat(vectors.count(COLLECTION)).isEqualTo(2);         // Rahul and Anjali left
        assertThat(result.steps().getLast().step()).isEqualTo("SHRED_KEY");
        assertThat(result.state()).isEqualTo(ErasureState.COMPLETED);
        assertThat(result.verification().keyDestroyed()).isTrue();
    }

    @Test
    void everyEraserIsIdempotent() {
        // Run them in plan order, twice each: the second run must find nothing to do.
        List<StoreEraser> inOrder = erasers.stream().sorted(Comparator.comparingInt(StoreEraser::order)).toList();
        for (StoreEraser eraser : inOrder) {
            assertThat(eraser.erase(priya).alreadyDone()).as(eraser.step() + " first run").isFalse();
            String before = everythingTheCompanyHolds();
            List<String> snapshots = vectors.listSnapshots(COLLECTION);
            assertThat(eraser.erase(priya).alreadyDone()).as(eraser.step() + " second run").isTrue();
            assertThat(everythingTheCompanyHolds()).as(eraser.step() + " changed nothing").isEqualTo(before);
            assertThat(vectors.listSnapshots(COLLECTION)).isEqualTo(snapshots);
        }
    }

    // ---------------------------------------------------------------- helpers

    /** Every byte of text the company keeps: chat, memory, cache, summaries and the trace file. */
    private String everythingTheCompanyHolds() {
        StringBuilder all = new StringBuilder();
        repo.messages.forEach(m -> all.append(m.content()).append('\n'));
        repo.memory.forEach(f -> all.append(f.fact()).append('\n'));
        repo.summaries.forEach(x -> all.append(x.content()).append('\n'));
        all.append(String.join("\n", repo.cacheTexts(repo.cacheKeys()).values())).append('\n');
        try {
            all.append(Files.exists(traces.file()) ? Files.readString(traces.file()) : "");
        } catch (java.io.IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
        return all.toString();
    }

    private ErasureWorkflow startWorker(ErasureActivities activities) {
        env = TestWorkflowEnvironment.newInstance();
        Worker worker = env.newWorker(QUEUE);
        worker.registerWorkflowImplementationTypes(ErasureWorkflowImpl.class);
        worker.registerActivitiesImplementations(activities);
        env.newWorker(ErasureWorkflowImpl.aiQueue(QUEUE)).registerActivitiesImplementations(activities);
        env.newWorker(ErasureWorkflowImpl.planQueue(QUEUE)).registerActivitiesImplementations(activities);
        env.start();
        client = env.getWorkflowClient();
        ErasureWorkflow workflow = client.newWorkflowStub(ErasureWorkflow.class, WorkflowOptions.newBuilder()
                .setWorkflowId("erasure-" + priya)
                .setTaskQueue(QUEUE)
                .build());
        WorkflowClient.start(workflow::erase, new ErasureRequest(priya, "agent-ravi", "Customer asked",
                Duration.ofDays(7).toSeconds(), 60, 30, 3));
        return workflow;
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

    /** Wraps the real activities: on attempt 1 of one step, does the work, then fails before reporting. */
    static class DiesAfterWork implements ErasureActivities {

        private final ErasureActivities real;
        private final String step;

        DiesAfterWork(ErasureActivities real, String step) {
            this.real = real;
            this.step = step;
        }

        @Override
        public ErasurePlan plan(UUID subjectId, RequestKind kind, List<String> purposes) {
            return real.plan(subjectId, kind, purposes);
        }

        @Override
        public com.forgetops.adversary.AdversaryModel.AttackSummary attack(UUID subjectId, String workflowId, int round) {
            return real.attack(subjectId, workflowId, round);
        }

        @Override
        public com.forgetops.score.ScoreModel.ScoreSummary score(com.forgetops.score.ScoreModel.ScoreRequest request) {
            return real.score(request);
        }

        @Override
        public com.forgetops.notary.NotaryModel.NotarySummary notarize(UUID certificateId) {
            return real.notarize(certificateId);
        }

        @Override
        public StepResult runStep(UUID subjectId, String step, List<String> purposes) {
            StepResult result = real.runStep(subjectId, step, purposes);
            if (step.equals(this.step) && Activity.getExecutionContext().getInfo().getAttempt() == 1) {
                throw new IllegalStateException("Connection lost before Temporal heard back");
            }
            return result;
        }

        @Override
        public VerifyResult verify(UUID subjectId, RequestKind kind, List<String> purposes, boolean keyRequired) {
            return real.verify(subjectId, kind, purposes, keyRequired);
        }

        @Override
        public RetentionCheck recheckRetention(UUID subjectId, String store, String purpose, RequestKind kind,
                                               List<String> purposes) {
            return real.recheckRetention(subjectId, store, purpose, kind, purposes);
        }
    }
}
