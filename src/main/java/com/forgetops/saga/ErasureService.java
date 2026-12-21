package com.forgetops.saga;

import com.forgetops.saga.ErasureModel.ErasureRequest;
import com.forgetops.saga.ErasureModel.ErasureState;
import com.forgetops.saga.ErasureModel.ErasureStatus;
import com.forgetops.subject.SubjectService;
import io.temporal.client.WorkflowClient;
import io.temporal.client.WorkflowException;
import io.temporal.client.WorkflowExecutionAlreadyStarted;
import io.temporal.client.WorkflowNotFoundException;
import io.temporal.client.WorkflowOptions;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.UUID;
import java.util.function.Predicate;

/**
 * The CLIENT side of the saga: what the REST API calls. It never erases anything itself;
 * it only starts workflows, drops signals into their mailbox and reads their status.
 */
@Service
public class ErasureService {

    private static final Duration POLL_EVERY = Duration.ofMillis(200);

    private final WorkflowClient client;
    private final SubjectService subjects;
    private final SagaProperties props;

    public ErasureService(WorkflowClient client, SubjectService subjects, SagaProperties props) {
        this.client = client;
        this.subjects = subjects;
        this.props = props;
    }

    /** One erasure per person at a time: the workflow id is derived from the subject id. */
    public static String workflowId(UUID subjectId) {
        return "erasure-" + subjectId;
    }

    /** Starts the saga and returns once the dry-run plan is ready (or after 20 seconds). */
    public ErasureStatus start(UUID subjectId, String requestedBy, String reason) {
        subjects.get(subjectId); // 404 for an unknown person, before anything is started
        ErasureWorkflow workflow = client.newWorkflowStub(ErasureWorkflow.class, WorkflowOptions.newBuilder()
                .setWorkflowId(workflowId(subjectId))
                .setTaskQueue(props.taskQueue())
                .build());
        ErasureRequest request = new ErasureRequest(subjectId, requestedBy, reason,
                props.approvalTimeout().toSeconds(), props.stepTimeout().toSeconds(),
                props.heartbeatTimeout().toSeconds(), props.maxAttempts());
        try {
            WorkflowClient.start(workflow::erase, request);
        } catch (WorkflowExecutionAlreadyStarted e) {
            throw new SagaExceptions.AlreadyRunning(subjectId);
        }
        return waitUntil(subjectId, s -> s.state() != ErasureState.PLANNING, Duration.ofSeconds(20));
    }

    public ErasureStatus status(UUID subjectId) {
        try {
            return stub(subjectId).status();
        } catch (WorkflowNotFoundException e) {
            throw new SagaExceptions.NoErasure(subjectId);
        }
    }

    public ErasureStatus approve(UUID subjectId, String by) {
        ErasureStatus now = requireState(subjectId, ErasureState.AWAITING_APPROVAL, "approve");
        if (by.equalsIgnoreCase(now.requestedBy())) {
            throw new SagaExceptions.SelfApproval(by);
        }
        stub(subjectId).approve(by);
        return waitUntil(subjectId, s -> s.state() != ErasureState.AWAITING_APPROVAL, Duration.ofSeconds(10));
    }

    public ErasureStatus reject(UUID subjectId, String by, String reason) {
        requireState(subjectId, ErasureState.AWAITING_APPROVAL, "reject");
        stub(subjectId).reject(by, reason);
        return waitUntil(subjectId, s -> s.state() != ErasureState.AWAITING_APPROVAL, Duration.ofSeconds(10));
    }

    public ErasureStatus retry(UUID subjectId, String by) {
        requireState(subjectId, ErasureState.BLOCKED, "retry");
        stub(subjectId).retry(by);
        return waitUntil(subjectId, s -> s.state() != ErasureState.BLOCKED, Duration.ofSeconds(10));
    }

    private ErasureStatus requireState(UUID subjectId, ErasureState expected, String action) {
        ErasureStatus now = status(subjectId);
        if (now.state() != expected) {
            throw new SagaExceptions.WrongState(action, now.state());
        }
        return now;
    }

    /** Signals are asynchronous; poll the query briefly so the caller sees the effect. */
    private ErasureStatus waitUntil(UUID subjectId, Predicate<ErasureStatus> done, Duration max) {
        long deadline = System.nanoTime() + max.toNanos();
        ErasureStatus last = null;
        while (System.nanoTime() < deadline) {
            try {
                last = stub(subjectId).status();
                if (done.test(last)) {
                    return last;
                }
            } catch (WorkflowException notReadyYet) {
                // a brand-new workflow can take a moment before it answers queries
            }
            sleep();
        }
        return last != null ? last : status(subjectId);
    }

    private ErasureWorkflow stub(UUID subjectId) {
        return client.newWorkflowStub(ErasureWorkflow.class, workflowId(subjectId));
    }

    private static void sleep() {
        try {
            Thread.sleep(POLL_EVERY);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while waiting for the erasure workflow", e);
        }
    }
}
