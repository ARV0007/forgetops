package com.forgetops.tracer;

import com.forgetops.saga.ErasureModel.EraseOutcome;
import com.forgetops.saga.ErasureModel.StepScope;
import com.forgetops.saga.StoreEraser;
import com.forgetops.subject.SubjectService;
import com.forgetops.tracer.TracerModel.ApplyResult;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Saga step 7: after the Cartographer adopted the exact copies, before the surgeon starts.
 * It must run while her messages and records still exist: they are what the Tracer compares against.
 * Only counts go into the step result (Temporal history); the phrases themselves never do: they go
 * into the evidence locker, encrypted under her key, for the steps that come after.
 */
@Component
public class TracerStep implements StoreEraser {

    public static final String STEP = "TRACE_PARAPHRASES";
    public static final String PSEUDO_STORE = "tracer.paraphrases";

    private final Tracer tracer;
    private final SubjectService subjects;

    public TracerStep(Tracer tracer, SubjectService subjects) {
        this.tracer = tracer;
        this.subjects = subjects;
    }

    @Override
    public String step() {
        return STEP;
    }

    @Override
    public List<String> stores() {
        return List.of(PSEUDO_STORE);
    }

    @Override
    public int order() {
        return 7;
    }

    @Override
    public String what() {
        return "Look for rephrased mentions of her (embeddings find look-alikes, an LLM judge decides) and cut them out";
    }

    /** Nobody can say in advance whether paraphrases exist, so it always runs while her data is readable. */
    @Override
    public boolean hasWork(UUID subjectId, Map<String, Integer> liveByStore) {
        return !subjects.get(subjectId).hasBeenShredded();
    }

    /** A rephrasing has no purpose of its own: only "forget me" looks for them. */
    @Override
    public boolean fullErasureOnly() {
        return true;
    }

    @Override
    public EraseOutcome erase(UUID subjectId) {
        return erase(subjectId, StepScope.everything());
    }

    /**
     * Day 10: inside a store under a legal hold nothing is cut. The rephrasing is adopted instead
     * (passport + phrases kept in the locker), so that store's own step cuts it once the hold is released.
     */
    @Override
    public EraseOutcome erase(UUID subjectId, StepScope scope) {
        ApplyResult r = tracer.apply(subjectId, scope.frozenStores());
        int handled = r.cutOut() + r.adopted();
        String human = r.needsHuman() == 0 ? "" : "; %d left for a human".formatted(r.needsHuman());
        return new EraseOutcome(handled, handled == 0 && r.evidenceKept() == 0,
                "Judged %d look-alike text(s) + %d follow-up(s): cut her out of %d, adopted %d, kept %d phrase(s) for later steps%s"
                        .formatted(r.judged(), r.followUps(), r.cutOut(), r.adopted(), r.evidenceKept(), human));
    }
}
