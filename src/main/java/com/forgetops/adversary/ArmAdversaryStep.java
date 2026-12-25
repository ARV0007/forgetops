package com.forgetops.adversary;

import com.forgetops.evidence.EvidenceLocker;
import com.forgetops.saga.ErasureModel.EraseOutcome;
import com.forgetops.saga.StoreEraser;
import com.forgetops.subject.SubjectService;
import com.forgetops.surgeon.NeedleFinder.Needle;
import com.forgetops.surgeon.NeedleFinder;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Day 12, saga step 2 (before anything is erased): take the Adversary's kit. Later steps erase her messages,
 * and with them the needles only they contained ("order 7731"); the Adversary, running just before her key
 * is destroyed, still needs all of them to recognise her. So they go into the evidence locker now, encrypted
 * under her key, a passport each. SHRED_KEY destroys them with everything else.
 * Only a count goes into the step result (Temporal's history): never a needle.
 */
@Component
public class ArmAdversaryStep implements StoreEraser {

    public static final String STEP = "ARM_ADVERSARY";
    public static final String PSEUDO_STORE = "adversary.kit";

    private final NeedleFinder needleFinder;
    private final EvidenceLocker locker;
    private final SubjectService subjects;

    public ArmAdversaryStep(NeedleFinder needleFinder, EvidenceLocker locker, SubjectService subjects) {
        this.needleFinder = needleFinder;
        this.locker = locker;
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
        return 2;
    }

    @Override
    public String what() {
        return "Take the Adversary's kit (her details, encrypted under her key) before anything is erased; "
                + "it attacks the company's AI before the key is destroyed";
    }

    /** Only while her data is readable: after the shred there is nothing to take, and nothing to attack with. */
    @Override
    public boolean hasWork(UUID subjectId, Map<String, Integer> liveByStore) {
        return !subjects.get(subjectId).hasBeenShredded();
    }

    /** The attack is about "forget me". A purpose withdrawal keeps her support data on purpose. */
    @Override
    public boolean fullErasureOnly() {
        return true;
    }

    /** Nothing of hers changes or disappears here: a legal hold doesn't stop it. */
    @Override
    public List<String> frozenBy() {
        return List.of();
    }

    @Override
    public EraseOutcome erase(UUID subjectId) {
        List<Needle> needles = needleFinder.find(subjectId);
        int kept = locker.keepKit(subjectId, needles);
        return new EraseOutcome(0, kept == 0,
                kept == 0 ? "The kit was already taken" : "Kit taken: %d needles, encrypted under her key".formatted(kept));
    }
}
