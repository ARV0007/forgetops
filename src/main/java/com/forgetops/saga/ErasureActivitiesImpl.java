package com.forgetops.saga;

import com.forgetops.adversary.Adversary;
import com.forgetops.adversary.AdversaryModel.AttackReport;
import com.forgetops.adversary.AdversaryModel.AttackSummary;
import com.forgetops.adversary.AdversaryModel.ReportKind;
import com.forgetops.adversary.AdversaryModel;
import com.forgetops.counsel.CounselModel.RequestKind;
import com.forgetops.saga.ErasureModel.EraseOutcome;
import com.forgetops.saga.ErasureModel.ErasurePlan;
import com.forgetops.saga.ErasureModel.RetentionCheck;
import com.forgetops.saga.ErasureModel.StepResult;
import com.forgetops.saga.ErasureModel.StepScope;
import com.forgetops.saga.ErasureModel.VerifyResult;
import com.forgetops.events.LineageCatchUp;
import com.forgetops.notary.Notary;
import com.forgetops.notary.NotaryModel.NotarySummary;
import com.forgetops.telemetry.Spans;
import com.forgetops.score.ForgetScoreService;
import com.forgetops.score.ScoreModel.ScoreRequest;
import com.forgetops.score.ScoreModel.ScoreSummary;
import com.forgetops.subject.SubjectExceptions;
import io.temporal.activity.Activity;
import io.temporal.activity.ActivityExecutionContext;
import io.temporal.failure.ApplicationFailure;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * The activities the Temporal worker runs. Each erase step runs on its own thread
 * while this thread sends Temporal a heartbeat every 2 seconds: "still alive, still working".
 * If the app dies, the heartbeats stop, Temporal notices within the heartbeat timeout and
 * hands the step to the next worker that comes up.
 */
@Component
public class ErasureActivitiesImpl implements ErasureActivities {

    private static final Logger log = LoggerFactory.getLogger(ErasureActivitiesImpl.class);
    private static final Duration HEARTBEAT_EVERY = Duration.ofSeconds(2);

    private final ErasurePlanner planner;
    private final Adversary adversary;
    private final ForgetScoreService scores;
    private final Notary notary;
    private final LineageCatchUp catchUp;
    private final Map<String, StoreEraser> erasers;
    private final String crashAfterStep;
    /**
     * Real threads, not virtual ones (Day 19). Virtual threads share a few real ones and are great for waiting, but
     * the Tracer computes for seconds without a pause: it kept everyone else on them waiting, Temporal's workflow
     * threads too, which then reported "potential deadlock". How many run at once is limited in TemporalConfig.
     */
    private static ThreadFactory realThread() {
        AtomicInteger no = new AtomicInteger();
        return work -> {
            Thread t = new Thread(work, "erase-step-" + no.incrementAndGet());
            t.setDaemon(true);
            return t;
        };
    }

    private final ExecutorService workers = Spans.carrying(Executors.newCachedThreadPool(realThread()));

    public ErasureActivitiesImpl(ErasurePlanner planner, Adversary adversary, ForgetScoreService scores,
                                 Notary notary, LineageCatchUp catchUp,
                                 List<StoreEraser> erasers,
                                 @Value("${forgetops.saga.crash-after-step:}") String crashAfterStep) {
        this.planner = planner;
        this.adversary = adversary;
        this.scores = scores;
        this.notary = notary;
        this.catchUp = catchUp;
        this.erasers = erasers.stream().collect(Collectors.toMap(StoreEraser::step, Function.identity()));
        this.crashAfterStep = crashAfterStep == null ? "" : crashAfterStep.trim();
        if (!this.crashAfterStep.isEmpty()) {
            log.warn("CHAOS TEST ARMED: the JVM will crash right after step {} finishes its work (first attempt only)",
                    this.crashAfterStep);
        }
    }

    @Override
    public ErasurePlan plan(UUID subjectId, RequestKind kind, List<String> purposes) {
        try {
            // Day 17: plan with every announced copy. If that's impossible right now, still show a plan: nothing is
            // erased before CATCH_UP_EVENTS, and that step doesn't let go.
            if (catchUp.enabled()) {
                waitWithHeartbeats(Activity.getExecutionContext(), workers.submit(() -> {
                    catchUp.await(Duration.ofSeconds(8));
                    return true;
                }), "CATCH_UP");
            }
        } catch (RuntimeException e) {
            log.warn("Planning for {} without knowing if every announced copy has arrived: {}", subjectId, e.getMessage());
        }
        try {
            return withHeartbeats("PLAN", () -> planner.plan(subjectId, kind == null ? RequestKind.ERASE_ALL : kind,
                    purposes == null ? List.of() : purposes));
        } catch (SubjectExceptions.NotFound | IllegalArgumentException e) {
            // Retrying won't make an unknown person appear, or an unknown purpose valid.
            throw ApplicationFailure.newNonRetryableFailure(e.getMessage(), "BadRequest");
        }
    }

    @Override
    public StepResult runStep(UUID subjectId, String step, List<String> purposes) {
        StoreEraser eraser = erasers.get(step);
        if (eraser == null) {
            throw ApplicationFailure.newNonRetryableFailure("No eraser registered for step " + step, "UnknownStep");
        }
        ActivityExecutionContext context = Activity.getExecutionContext();
        int attempt = context.getInfo().getAttempt();
        String startedAt = Instant.now().toString();

        // Day 10: a hold placed after the plan was approved still wins. Check right before touching anything.
        Optional<String> hold = planner.heldNow(subjectId, eraser);
        if (hold.isPresent()) {
            log.info("Erase step {} for subject {} not run: legal hold {}", step, subjectId, hold.get());
            return new StepResult(step, attempt, 0, false, "Not run: legal hold " + hold.get() + " freezes it",
                    startedAt, Instant.now().toString(), true);
        }
        StepScope scope = new StepScope(purposes == null ? null : List.copyOf(purposes), planner.frozenStores(subjectId));
        log.info("Erase step {} for subject {}: attempt {}{}", step, subjectId, attempt,
                scope.allPurposes() ? "" : " (purposes " + scope.purposes() + ")");

        Future<EraseOutcome> work = workers.submit(() -> eraser.erase(subjectId, scope));
        EraseOutcome outcome = waitWithHeartbeats(context, work, step);
        log.info("Erase step {} for subject {} done: {}", step, subjectId, outcome.detail());

        if (attempt == 1 && step.equals(crashAfterStep)) {
            // Fault injection: the work is done, but Temporal has NOT been told. halt() skips
            // every shutdown hook, exactly like kill -9 or a power cut.
            log.error("CHAOS: {} finished its work; crashing the JVM now, before Temporal hears about it", step);
            System.out.flush();
            Runtime.getRuntime().halt(137);
        }
        return new StepResult(step, attempt, outcome.copiesErased(), outcome.alreadyDone(), outcome.detail(),
                startedAt, Instant.now().toString());
    }

    @Override
    public AttackSummary attack(UUID subjectId, String workflowId, int round) {
        ActivityExecutionContext context = Activity.getExecutionContext();
        log.info("Adversary round {} for subject {}: attempt {}", round, subjectId, context.getInfo().getAttempt());
        Future<AttackReport> work = workers.submit(() -> adversary.attack(subjectId, ReportKind.ERASURE, workflowId, round));
        return AdversaryModel.summary(waitWithHeartbeats(context, work, "ATTACK"));
    }

    @Override
    public VerifyResult verify(UUID subjectId, RequestKind kind, List<String> purposes, boolean keyRequired) {
        return withHeartbeats("VERIFY", () -> planner.verify(subjectId, kind == null ? RequestKind.ERASE_ALL : kind,
                purposes == null ? List.of() : purposes, keyRequired));
    }

    @Override
    public ScoreSummary score(ScoreRequest request) {
        return withHeartbeats("SCORE", () -> scores.certify(request));
    }

    @Override
    public NotarySummary notarize(UUID certificateId) {
        return withHeartbeats("NOTARIZE", () -> notary.notarize(certificateId));
    }

    @Override
    public RetentionCheck recheckRetention(UUID subjectId, String store, String purpose, RequestKind kind,
                                           List<String> purposes) {
        return withHeartbeats("RETENTION", () -> planner.recheckRetention(subjectId, store, purpose,
                kind == null ? RequestKind.ERASE_ALL : kind, purposes == null ? List.of() : purposes));
    }

    @PreDestroy
    void stopWorkers() {
        workers.shutdownNow();
    }

    /**
     * Day 19: every activity says "still alive", not only the erase steps. On a busy day planning takes longer than
     * the heartbeat timeout; without a sign of life Temporal gave up on it, tried again, and made the queue longer.
     */
    private <T> T withHeartbeats(String what, Callable<T> work) {
        return waitWithHeartbeats(Activity.getExecutionContext(), workers.submit(work), what);
    }

    private static <T> T waitWithHeartbeats(ActivityExecutionContext context, Future<T> work, String step) {
        while (true) {
            try {
                return work.get(HEARTBEAT_EVERY.toMillis(), TimeUnit.MILLISECONDS);
            } catch (TimeoutException stillWorking) {
                try {
                    context.heartbeat(step);
                } catch (RuntimeException cancelled) {
                    work.cancel(true);
                    throw cancelled;
                }
            } catch (ExecutionException failed) {
                if (failed.getCause() instanceof RuntimeException runtime) {
                    throw runtime;
                }
                throw new IllegalStateException(step + " failed", failed.getCause());
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                work.cancel(true);
                throw new IllegalStateException(step + " was interrupted", interrupted);
            }
        }
    }
}
