package com.forgetops.saga;

import com.forgetops.saga.ErasureModel.RetentionRequest;
import com.forgetops.saga.ErasureModel.RetentionStatus;
import io.temporal.workflow.QueryMethod;
import io.temporal.workflow.SignalMethod;
import io.temporal.workflow.WorkflowInterface;
import io.temporal.workflow.WorkflowMethod;

/**
 * Day 10: the retention timer. "Keep her invoices until 31 Dec 2033, then erase them" is a durable
 * timer in Temporal: it survives restarts, deployments and years of nothing happening.
 * Workflow id "retention-{subjectId}".
 */
@WorkflowInterface
public interface RetentionWorkflow {

    @WorkflowMethod
    RetentionStatus retain(RetentionRequest request);

    /** A legal hold was placed or released: look again if waiting for one. */
    @SignalMethod
    void holdsChanged();

    @QueryMethod
    RetentionStatus status();
}
