package com.forgetops.saga;

import com.forgetops.counsel.Counsel;
import com.forgetops.counsel.CounselModel.RequestKind;
import com.forgetops.counsel.LegalHoldService;
import com.forgetops.saga.ErasureModel.ErasureRequest;
import com.forgetops.saga.ErasureModel.ErasureState;
import com.forgetops.saga.ErasureModel.ErasureStatus;
import com.forgetops.saga.ErasureModel.RetentionStatus;
import com.forgetops.subject.SubjectService;
import com.forgetops.telemetry.Attr;
import com.forgetops.telemetry.Spans;
import io.temporal.client.WorkflowClient;
import io.temporal.client.WorkflowException;
import io.temporal.client.WorkflowExecutionAlreadyStarted;
import io.temporal.client.WorkflowNotFoundException;
import io.temporal.client.WorkflowOptions;
import io.temporal.client.WorkflowServiceException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.function.Predicate;

/**
 * The CLIENT side of the saga: what the REST API calls. It never erases anything itself;
 * it only starts workflows, drops signals into their mailbox and reads their status.
 */
@Service
public class ErasureService {

    private static final long FIRST_POLL_MS = 50;
    private static final long SLOWEST_POLL_MS = 1600;

    private static final Logger log = LoggerFactory.getLogger(ErasureService.class);

    private final WorkflowClient client;
    private final SubjectService subjects;
    private final SagaProperties props;
    private final Counsel counsel;

    public ErasureService(WorkflowClient client, SubjectService subjects, SagaProperties props, Counsel counsel) {
        this.client = client;
        this.subjects = subjects;
        this.props = props;
        this.counsel = counsel;
    }

    /** One erasure per person at a time: the workflow id is derived from the subject id. */
    public static String workflowId(UUID subjectId) {
        return "erasure-" + subjectId;
    }

    /** Starts a full erasure ("forget me"). */
    public ErasureStatus start(UUID subjectId, String requestedBy, String reason) {
        return start(subjectId, requestedBy, reason, RequestKind.ERASE_ALL, List.of());
    }

    /** Starts the saga and returns once the dry-run plan is ready (or after 20 seconds). */
    public ErasureStatus start(UUID subjectId, String requestedBy, String reason, RequestKind kind,
                               List<String> purposes) {
        subjects.get(subjectId); // 404 for an unknown person, before anything is started
        RequestKind k = kind == null ? RequestKind.ERASE_ALL : kind;
        List<String> checked = counsel.validate(k, purposes);    // 400 for an unknown purpose
        ErasureWorkflow workflow = client.newWorkflowStub(ErasureWorkflow.class, WorkflowOptions.newBuilder()
                .setWorkflowId(workflowId(subjectId))
                .setTaskQueue(props.taskQueue())
                .build());
        ErasureRequest request = new ErasureRequest(subjectId, requestedBy, reason, k, checked,
                props.approvalTimeout().toSeconds(), props.stepTimeout().toSeconds(),
                props.heartbeatTimeout().toSeconds(), props.maxAttempts());
        try {
            WorkflowClient.start(workflow::erase, request);
        } catch (WorkflowExecutionAlreadyStarted e) {
            throw new SagaExceptions.AlreadyRunning(subjectId);
        }
        // Started, whatever happens next. If Temporal is too busy to say how far it is, the answer is "planning".
        return waitUntil(subjectId, s -> s.state() != ErasureState.PLANNING, Duration.ofSeconds(20),
                new ErasureStatus(workflowId(subjectId), subjectId, ErasureState.PLANNING, requestedBy, reason, null, null,
                        null, null, null, List.of(), null, null, null));
    }

    public ErasureStatus status(UUID subjectId) {
        try {
            return stub(subjectId).status();
        } catch (WorkflowNotFoundException e) {
            throw new SagaExceptions.NoErasure(subjectId);
        } catch (WorkflowServiceException e) {
            throw new SagaExceptions.Busy(e);
        }
    }

    public ErasureStatus approve(UUID subjectId, String by) {
        ErasureStatus now = requireState(subjectId, ErasureState.AWAITING_APPROVAL, "approve");
        if (by.equalsIgnoreCase(now.requestedBy())) {
            throw new SagaExceptions.SelfApproval(by);
        }
        waited("wait for approval", now);
        stub(subjectId).approve(by);
        return waitUntil(subjectId, s -> s.state() != ErasureState.AWAITING_APPROVAL, Duration.ofSeconds(10), now);
    }

    public ErasureStatus reject(UUID subjectId, String by, String reason) {
        ErasureStatus now = requireState(subjectId, ErasureState.AWAITING_APPROVAL, "reject");
        waited("wait for approval", now);
        stub(subjectId).reject(by, reason);
        return waitUntil(subjectId, s -> s.state() != ErasureState.AWAITING_APPROVAL, Duration.ofSeconds(10), now);
    }

    /** Day 10: her retention timer (keeps invoices until the law allows erasing them). */
    public RetentionStatus retention(UUID subjectId) {
        try {
            return client.newWorkflowStub(RetentionWorkflow.class, RetentionWorkflowImpl.workflowId(subjectId)).status();
        } catch (WorkflowNotFoundException e) {
            throw new SagaExceptions.NoErasure(subjectId);
        }
    }

    /**
     * Day 10: a hold was placed or released. Tell her running erasure and her retention timer,
     * so whichever is waiting looks again now (they also look again every day on their own).
     */
    @EventListener
    public void onHoldsChanged(LegalHoldService.HoldsChanged event) {
        signal(workflowId(event.subjectId()));
        signal(RetentionWorkflowImpl.workflowId(event.subjectId()));
    }

    private void signal(String id) {
        try {
            client.newUntypedWorkflowStub(id).signal("holdsChanged");
        } catch (WorkflowNotFoundException notRunning) {
            // nothing is waiting: fine
        } catch (RuntimeException e) {
            log.warn("Could not tell {} that holds changed (it will look again within a day): {}", id, e.getMessage());
        }
    }

    public ErasureStatus retry(UUID subjectId, String by) {
        ErasureStatus now = requireState(subjectId, ErasureState.BLOCKED, "retry");
        if (now.repairNeeded() && by.equalsIgnoreCase(now.requestedBy())) {
            // Day 12: the repair erases copies nobody approved yet, so it needs the same four eyes as the plan.
            throw new SagaExceptions.SelfApproval(by);
        }
        waited("wait for a human", now);
        stub(subjectId).retry(by);
        return waitUntil(subjectId, s -> s.state() != ErasureState.BLOCKED, Duration.ofSeconds(10), now);
    }

    /** Day 18: the hours an erasure waited for a person are part of its timeline too. */
    private static void waited(String name, ErasureStatus until) {
        if (until.traceparent() != null && until.stateSince() != null) {
            Spans.waited(name, until.traceparent(), Instant.parse(until.stateSince()), now ->
                    now.put(Attr.SUBJECT, until.subjectId().toString()).put(Attr.WAITED_FOR, until.state().name()));
        }
    }

    private ErasureStatus requireState(UUID subjectId, ErasureState expected, String action) {
        ErasureStatus now = status(subjectId);
        if (now.state() != expected) {
            throw new SagaExceptions.WrongState(action, now.state());
        }
        return now;
    }

    /**
     * Signals are asynchronous; poll the query briefly so the caller sees the effect. Day 19: soon at first, then
     * less and less often. At a steady 5 times a second, 200 waiting people were 1,000 questions a second.
     */
    private ErasureStatus waitUntil(UUID subjectId, Predicate<ErasureStatus> done, Duration max,
                                    ErasureStatus ifNobodyAnswers) {
        long deadline = System.nanoTime() + max.toNanos();
        ErasureStatus last = null;
        long pause = FIRST_POLL_MS;
        while (System.nanoTime() < deadline) {
            try {
                last = stub(subjectId).status();
                if (done.test(last)) {
                    return last;
                }
            } catch (WorkflowException notReadyYet) {
                // a brand-new workflow can take a moment before it answers queries
            }
            sleep(pause);
            pause = Math.min(pause * 2, SLOWEST_POLL_MS);
        }
        return last != null ? last : ifNobodyAnswers;
    }

    private ErasureWorkflow stub(UUID subjectId) {
        return client.newWorkflowStub(ErasureWorkflow.class, workflowId(subjectId));
    }

    private static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while waiting for the erasure workflow", e);
        }
    }
}
