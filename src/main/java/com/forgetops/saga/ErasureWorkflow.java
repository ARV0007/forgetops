package com.forgetops.saga;

import com.forgetops.saga.ErasureModel.ErasureRequest;
import com.forgetops.saga.ErasureModel.ErasureStatus;
import io.temporal.workflow.QueryMethod;
import io.temporal.workflow.SignalMethod;
import io.temporal.workflow.WorkflowInterface;
import io.temporal.workflow.WorkflowMethod;

/**
 * One erasure request = one workflow run, with workflow id "erasure-{subjectId}".
 *
 *  - the workflow method runs the whole saga (plan, wait for approval, erase, verify)
 *  - signals are notes dropped into the workflow's mailbox (approve, reject, retry, holdsChanged)
 *  - the query is a window: anyone can look at the current status, nothing changes
 */
@WorkflowInterface
public interface ErasureWorkflow {

    @WorkflowMethod
    ErasureStatus erase(ErasureRequest request);

    @SignalMethod
    void approve(String by);

    @SignalMethod
    void reject(String by, String reason);

    @SignalMethod
    void retry(String by);

    /** Day 10: a legal hold for this person was placed or released; re-plan if waiting for one. */
    @SignalMethod
    void holdsChanged();

    @QueryMethod
    ErasureStatus status();
}
