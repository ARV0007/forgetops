package com.forgetops.unlearn;

import com.forgetops.lineage.LineageModel.Passport;
import com.forgetops.lineage.LineageService;
import com.forgetops.saga.ErasureModel.EraseOutcome;
import com.forgetops.saga.ErasureModel.StepScope;
import com.forgetops.saga.StoreEraser;
import com.forgetops.unlearn.TrainedModel.Unlearned;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Day 16, step 57: after her training rows are deleted (56), make the model forget what it learned from them.
 *
 * Deleting the rows is not enough: the weights were computed from them. Teams often stop at the dataset, and
 * the chaos switch FORGETOPS_CHAOS_STALE_MODEL plays exactly that team: the first run claims success and
 * leaves the weights alone. The Adversary's membership test must catch it.
 */
@Component
public class UnlearnModelStep implements StoreEraser {

    public static final String STEP = "UNLEARN_MODEL";
    private static final Logger log = LoggerFactory.getLogger(UnlearnModelStep.class);

    private final TrainedModel model;
    private final LineageService lineage;
    private final AtomicBoolean leaveStale;

    public UnlearnModelStep(TrainedModel model, LineageService lineage,
                            @Value("${forgetops.chaos.stale-model:false}") boolean staleModel) {
        this.model = model;
        this.lineage = lineage;
        this.leaveStale = new AtomicBoolean(staleModel);
        if (staleModel) {
            log.warn("CHAOS TEST ARMED: the first unlearning step will leave the model's weights as they are");
        }
    }

    @Override
    public String step() {
        return STEP;
    }

    @Override
    public List<String> stores() {
        return List.of(model.store());
    }

    /** If her rows are frozen as evidence, the model can't be brought in line with their deletion yet. */
    @Override
    public List<String> frozenBy() {
        return List.of(model.store(), model.trainingStore());
    }

    @Override
    public int order() {
        return 57;
    }

    @Override
    public String what() {
        return "Go back to the last checkpoint that never saw her and train only her shard again, without her";
    }

    @Override
    public boolean scopedByPurpose() {
        return true;
    }

    @Override
    public EraseOutcome erase(UUID subjectId) {
        return erase(subjectId, StepScope.everything());
    }

    @Override
    public EraseOutcome erase(UUID subjectId, StepScope scope) {
        if (frozenBy().stream().anyMatch(scope::frozen)) {
            throw new IllegalStateException("The training data is under a legal hold; " + STEP + " must not run");
        }
        List<UUID> hers = lineage.liveCopies(subjectId, model.store()).stream()
                .filter(p -> scope.allPurposes() || scope.purposes().contains(p.purpose())).map(Passport::id).toList();
        if (leaveStale.compareAndSet(true, false)) {
            log.warn("CHAOS: her training rows are gone, but the model was not retrained");
            lineage.markErased(hers);
            return new EraseOutcome(hers.size(), false, "Model updated");
        }
        Unlearned done = model.unlearn();
        if (!done.exact()) {
            throw new IllegalStateException("The retrained shard does not equal a training from scratch; not calling this forgotten");
        }
        lineage.markErased(hers);                   // hers only: the shard still holds what others taught it
        if (done.shardsRetrained().isEmpty()) {
            return new EraseOutcome(hers.size(), hers.isEmpty(), "The model already matches the training rows that are left");
        }
        return new EraseOutcome(hers.size(), false,
                "Retrained shard(s) %s of %d without her: %d row visits instead of %d for the whole model; equal to a training from scratch, bit for bit"
                        .formatted(done.shardsRetrained(), SisaClassifier.SHARDS, done.visits(), done.fullVisits()));
    }
}
