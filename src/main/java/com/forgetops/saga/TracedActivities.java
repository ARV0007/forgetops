package com.forgetops.saga;

import com.forgetops.adversary.AdversaryModel.AttackSummary;
import com.forgetops.counsel.CounselModel.RequestKind;
import com.forgetops.notary.NotaryModel.NotarySummary;
import com.forgetops.saga.ErasureModel.ErasurePlan;
import com.forgetops.saga.ErasureModel.RetentionCheck;
import com.forgetops.saga.ErasureModel.StepResult;
import com.forgetops.saga.ErasureModel.VerifyResult;
import com.forgetops.score.ScoreModel.ScoreRequest;
import com.forgetops.score.ScoreModel.ScoreSummary;
import com.forgetops.telemetry.Attr;
import com.forgetops.telemetry.Spans;

import java.util.List;
import java.util.UUID;

/**
 * Day 18: the same activities, each as a bar on the erasure's timeline. A retry is a bar of its own, so a step
 * that failed twice and then worked shows three. What a step says about itself in words ("detail") stays out.
 */
public class TracedActivities implements ErasureActivities {

    private final ErasureActivities next;

    public TracedActivities(ErasureActivities next) {
        this.next = next;
    }

    @Override
    public ErasurePlan plan(UUID subjectId, RequestKind kind, List<String> purposes) {
        return Spans.in("plan", now -> {
            now.put(Attr.SUBJECT, subjectId.toString()).put(Attr.KIND, kind == null ? null : kind.name());
            ErasurePlan plan = next.plan(subjectId, kind, purposes);
            now.put(Attr.COPIES, plan.totalLiveCopies());
            return plan;
        });
    }

    @Override
    public StepResult runStep(UUID subjectId, String step, List<String> purposes) {
        return Spans.in("step " + step, now -> {
            now.put(Attr.SUBJECT, subjectId.toString()).put(Attr.STEP, step);
            StepResult r = next.runStep(subjectId, step, purposes);
            now.put(Attr.ATTEMPT, r.attempt()).put(Attr.COPIES, r.copiesErased())
                    .put(Attr.OUTCOME, r.waitingForHold() ? "ON_HOLD" : r.alreadyDone() ? "ALREADY_DONE" : "DONE");
            return r;
        });
    }

    @Override
    public AttackSummary attack(UUID subjectId, String workflowId, int round) {
        return Spans.in("attack", now -> {
            now.put(Attr.SUBJECT, subjectId.toString()).put(Attr.ROUND, round);
            AttackSummary a = next.attack(subjectId, workflowId, round);
            now.put(Attr.FOUND, a.leaks() + a.exposures()).put(Attr.OUTCOME, a.blocking() ? "FOUND_HER" : "CLEAN");
            return a;
        });
    }

    @Override
    public VerifyResult verify(UUID subjectId, RequestKind kind, List<String> purposes, boolean keyRequired) {
        return Spans.in("verify", now -> {
            VerifyResult v = next.verify(subjectId, kind, purposes, keyRequired);
            now.put(Attr.SUBJECT, subjectId.toString()).put(Attr.OUTCOME, v.clean() ? "CLEAN" : "GAPS");
            return v;
        });
    }

    @Override
    public ScoreSummary score(ScoreRequest request) {
        return Spans.in("score", now -> {
            ScoreSummary s = next.score(request);
            now.put(Attr.SCORE, s.score()).put(Attr.OUTCOME, s.grade());
            return s;
        });
    }

    @Override
    public NotarySummary notarize(UUID certificateId) {
        return Spans.in("notarize", now -> next.notarize(certificateId));
    }

    @Override
    public RetentionCheck recheckRetention(UUID subjectId, String store, String purpose, RequestKind kind,
                                           List<String> purposes) {
        return Spans.in("recheck retention", now -> next.recheckRetention(subjectId, store, purpose, kind, purposes));
    }
}
