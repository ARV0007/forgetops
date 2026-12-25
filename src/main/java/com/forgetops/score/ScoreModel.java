package com.forgetops.score;

import com.forgetops.counsel.CounselModel.RequestKind;
import com.forgetops.saga.ErasureModel.VerifyResult;

import java.util.List;
import java.util.UUID;

/** Day 13: the Forget Score and the certificate body it is stored in. No personal data anywhere in here. */
public final class ScoreModel {

    private ScoreModel() {
    }

    public enum Status { PASS, PARTIAL, FAIL, NOT_APPLICABLE, NOT_TESTED }

    /**
     * FORGOTTEN        95 or more, nothing failed, nothing left untested
     * NOT_PROVEN       nothing failed outright, but something was untested or doubtful
     * NOT_FORGOTTEN    a hard failure: a copy, her key, an answer or a vector of hers is still there
     * WITHDRAWAL_DONE  she withdrew some purposes only; nobody claims she was forgotten
     */
    public enum Grade { FORGOTTEN, NOT_PROVEN, NOT_FORGOTTEN, WITHDRAWAL_DONE }

    /** One measured check. percent: how much of it passed (0 when it was not tested). */
    public record Component(String name, int weight, int percent, Status status, boolean hardFailure, String detail) {
    }

    public record ForgetScore(int value, Grade grade, boolean capped, List<Component> components, List<String> notes) {
    }

    /** What the workflow asks for when an erasure ends. */
    public record ScoreRequest(UUID subjectId, String workflowId, String runId, RequestKind kind, List<String> purposes,
                               String state, VerifyResult verification, String startedAt) {
    }

    /** What goes into Temporal's history and the erasure's status. */
    public record ScoreSummary(int score, String grade, UUID certificateId, String bodySha256) {
    }

    /** body: canonical JSON, exactly the bytes behind bodySha256. signature, keyId: null until the Notary signs (Day 14). */
    public record Certificate(UUID id, UUID subjectId, String workflowId, String runId, int score, String grade,
                              String body, String bodySha256, String signature, String keyId,
                              String issuedAt) {
    }
}
