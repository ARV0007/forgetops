package com.forgetops.saga;

import com.forgetops.ai.AiConfig.CompanyProperties;
import com.forgetops.ai.TraceLog;
import com.forgetops.company.CompanyBackupService;
import com.forgetops.company.ForgetOpsClient;
import com.forgetops.company.InProcessForgetOpsClient;
import com.forgetops.company.SupportAgent;
import com.forgetops.erasure.VectorErasureService;
import com.forgetops.keyvault.InMemoryKeyVault;
import com.forgetops.lineage.LineageService;
import com.forgetops.saga.ErasureModel.ErasurePlan;
import com.forgetops.saga.ErasureModel.ErasureRequest;
import com.forgetops.saga.ErasureModel.ErasureState;
import com.forgetops.saga.ErasureModel.ErasureStatus;
import com.forgetops.saga.ErasureModel.Gap;
import com.forgetops.saga.ErasureModel.PlannedStep;
import com.forgetops.saga.ErasureModel.StepResult;
import com.forgetops.saga.ErasureModel.VerifyResult;
import com.forgetops.subject.SubjectService;
import com.forgetops.subject.SubjectViews.RecordView;
import com.forgetops.testsupport.AiFakes.FakeChatModel;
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

import java.nio.file.Path;
import java.time.Duration;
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

    @TempDir
    Path tmp;

    private TestWorkflowEnvironment env;
    private WorkflowClient client;
    private FakeSubjectRepository subjects;
    private InMemoryKeyVault keyVault;
    private SubjectService subjectService;
    private LineageService lineage;
    private InMemoryVectorStore vectors;
    private ErasureActivitiesImpl realActivities;
    private UUID priya;
    private UUID rahul;

    @BeforeEach
    void setUp() {
        subjects = new FakeSubjectRepository();
        FakeStoreRepository stores = new FakeStoreRepository();
        lineage = new LineageService(new FakePassportRepository(stores), stores, subjects);
        keyVault = new InMemoryKeyVault();
        subjectService = new SubjectService(subjects, keyVault, lineage);
        ForgetOpsClient forgetOps = new InProcessForgetOpsClient(subjects, subjectService, lineage);
        vectors = new InMemoryVectorStore();
        SupportAgent agent = new SupportAgent(new FakeChatModel(), new FakeEmbeddingModel(), vectors,
                new FakeCompanyRepository(), new TraceLog(tmp.resolve("t.jsonl")), forgetOps,
                new CompanyProperties("unused", 3));

        agent.handle("cust-priya", null, "Hi, I am Priya. Call me on +91 98765 43210. I live at 12 MG Road, Indore.");
        agent.handle("cust-rahul", null, "Hello, this is Rahul from Pune. Where is my refund?");
        new CompanyBackupService(vectors, forgetOps).backupVectors();
        priya = subjects.findByExternalRef("cust-priya").orElseThrow().id();
        rahul = subjects.findByExternalRef("cust-rahul").orElseThrow().id();
        subjectService.addRecord(priya, "phone", "+91 98765 43210", "delivery");
        subjectService.addRecord(rahul, "phone", "+91 90000 11111", "delivery");

        List<StoreEraser> erasers = List.of(
                new KeyShredEraser(subjectService),                                    // listed first on purpose:
                new VectorPurgeEraser(new VectorErasureService(vectors, lineage)));    // the planner sorts by order
        ErasurePlanner planner = new ErasurePlanner(lineage, stores, subjectService, keyVault, erasers);
        realActivities = new ErasureActivitiesImpl(planner, erasers, "");
    }

    @AfterEach
    void tearDown() {
        if (env != null) {
            env.close();
        }
    }

    @Test
    void thePlanListsTheStepsShredLastAndReportsStoresWithoutAnEraser() {
        ErasureWorkflow workflow = startWorker(realActivities);
        ErasurePlan plan = waitFor(workflow, ErasureState.AWAITING_APPROVAL).plan();

        assertThat(plan.steps()).extracting(PlannedStep::step).containsExactly("PURGE_VECTORS", "SHRED_KEY");
        assertThat(plan.gaps()).extracting(Gap::store).contains("chat.transcripts")
                .doesNotContain(CHUNKS, "backups.qdrant", "postgres.personal_record");
        // A dry run really is dry: her data is all still there.
        assertThat(lineage.liveCopies(priya, CHUNKS)).hasSize(1);
        assertThat(keyVault.keyExists(subjectService.get(priya).keyName())).isTrue();
        assertThat(subjectService.readRecords(priya)).allMatch(RecordView::readable);
    }

    @Test
    void anApprovedSagaPurgesHerVectorsAndShredsHerKeyButNotRahuls() {
        ErasureWorkflow workflow = startWorker(realActivities);
        waitFor(workflow, ErasureState.AWAITING_APPROVAL);

        workflow.approve("dpo-meera");
        ErasureStatus result = WorkflowStub.fromTyped(workflow).getResult(ErasureStatus.class);

        // Her vectors and her key are gone; copies in stores without an eraser are reported, not hidden.
        assertThat(result.state()).isEqualTo(ErasureState.COMPLETED_WITH_GAPS);
        VerifyResult check = result.verification();
        assertThat(check.keyDestroyed()).isTrue();
        assertThat(check.liveByStore()).doesNotContainKeys(CHUNKS, "backups.qdrant", "postgres.personal_record");
        assertThat(vectors.findByPayload(COLLECTION, "customer_ref", "cust-priya", 10)).isEmpty();
        assertThat(subjectService.readRecords(priya)).noneMatch(RecordView::readable);

        // Rahul never asked: still searchable, key intact, record readable.
        assertThat(vectors.findByPayload(COLLECTION, "customer_ref", "cust-rahul", 10)).hasSize(1);
        assertThat(keyVault.keyExists(subjectService.get(rahul).keyName())).isTrue();
        assertThat(subjectService.readRecords(rahul)).allMatch(RecordView::readable);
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

        StepResult purge = result.steps().get(0);
        assertThat(purge.step()).isEqualTo("PURGE_VECTORS");
        assertThat(purge.attempt()).isEqualTo(2);            // Temporal retried it...
        assertThat(purge.alreadyDone()).isTrue();             // ...and the retry found nothing left to do
        // Purged ONCE: snapshot-1 was replaced by snapshot-2. A second purge would have made snapshot-3.
        assertThat(vectors.listSnapshots(COLLECTION)).containsExactly("support_chunks-snapshot-2");
        assertThat(vectors.count(COLLECTION)).isEqualTo(1);         // only Rahul left
        assertThat(result.steps().get(1).step()).isEqualTo("SHRED_KEY");
        assertThat(result.verification().keyDestroyed()).isTrue();
    }

    @Test
    void theErasersAreIdempotent() {
        VectorPurgeEraser purge = new VectorPurgeEraser(new VectorErasureService(vectors, lineage));
        KeyShredEraser shred = new KeyShredEraser(subjectService);

        assertThat(purge.erase(priya).alreadyDone()).isFalse();
        List<String> snapshotsAfterFirstRun = vectors.listSnapshots(COLLECTION);
        assertThat(purge.erase(priya).alreadyDone()).isTrue();
        assertThat(vectors.listSnapshots(COLLECTION)).isEqualTo(snapshotsAfterFirstRun);

        assertThat(shred.erase(priya).alreadyDone()).isFalse();
        assertThat(shred.erase(priya).alreadyDone()).isTrue();
    }

    // ---------------------------------------------------------------- helpers

    private ErasureWorkflow startWorker(ErasureActivities activities) {
        env = TestWorkflowEnvironment.newInstance();
        Worker worker = env.newWorker(QUEUE);
        worker.registerWorkflowImplementationTypes(ErasureWorkflowImpl.class);
        worker.registerActivitiesImplementations(activities);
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
        public ErasurePlan plan(UUID subjectId) {
            return real.plan(subjectId);
        }

        @Override
        public StepResult runStep(UUID subjectId, String step) {
            StepResult result = real.runStep(subjectId, step);
            if (step.equals(this.step) && Activity.getExecutionContext().getInfo().getAttempt() == 1) {
                throw new IllegalStateException("Connection lost before Temporal heard back");
            }
            return result;
        }

        @Override
        public VerifyResult verify(UUID subjectId) {
            return real.verify(subjectId);
        }
    }
}
