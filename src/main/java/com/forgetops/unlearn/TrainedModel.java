package com.forgetops.unlearn;

import java.util.Set;

/**
 * Day 16: how ForgetOps reaches a model the company trained on customer data. The company implements it;
 * ForgetOps never touches weights itself. Read-only except unlearn().
 */
public interface TrainedModel {

    /** The store name of the model, e.g. "ml.intent_model". Its copies are "shard:{n}". */
    String store();

    /** The store its training rows live in: a hold there freezes the model too. */
    String trainingStore();

    /**
     * Make every part of the model match today's training rows again, retraining only what no longer does.
     * Idempotent: a second call finds nothing to do.
     *
     * @param shardsRetrained shards that had learned from rows that are gone (or changed)
     * @param visits          rows shown to the model now (counting repeats)
     * @param fullVisits      what retraining everything from scratch would have cost
     * @param exact           the retrained shards equal a training from scratch, bit for bit
     */
    record Unlearned(Set<Integer> shardsRetrained, long visits, long fullVisits, boolean exact) {
    }

    Unlearned unlearn();

    /** Has it been trained at all? */
    boolean trained();

    /** The label this message would be trained with. */
    int labelOf(String text);

    /** How sure the whole model is that this text has this label (0 to 1). */
    double confidence(String text, int label);

    /**
     * @param exclusiveWords how many words of the message no OTHER training row contains
     * @param shards         where the model nevertheless knows one of those words. Only this customer's own
     *                       rows can have taught it that, whether they are still there or not
     */
    record Traces(int exclusiveWords, Set<Integer> shards) {
    }

    Traces traces(String customerRef, String message);
}
