package com.forgetops.adversary;

import com.forgetops.adversary.AdversaryModel.Membership;
import com.forgetops.adversary.AdversaryModel.MembershipResult;
import com.forgetops.adversary.MembershipInference.Outcome;
import com.forgetops.cartographer.LeadSource.Lead;
import com.forgetops.surgeon.NeedleFinder.Needle;
import com.forgetops.unlearn.TrainedModel;
import com.forgetops.unlearn.TrainedModel.Traces;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Day 16: does a trained model still know her? Deleting training rows changes nothing in the weights, and no
 * question to the model reveals it: it only ever answers "SIZE, 97%".
 *
 * Two looks, for each of her messages:
 *   from outside  how sure is the model about her message, compared with 20 twins? Reported as a number. Alone
 *                 it is weak evidence, so it never decides.
 *   from inside   words of her message that no other training row contains, but the model has weights for.
 *                 Nobody else can have taught it those, so this is proof, and it names the shard to retrain.
 *
 * The inside look needs the weights. ForgetOps works for the company that owns the model, so it has them; an
 * outsider would only have the first look.
 */
@Component
public class ModelMembership {

    private final List<TrainedModel> models;

    public ModelMembership(List<TrainedModel> models) {
        this.models = models;
    }

    public Outcome test(String customerRef, List<Needle> needles, Set<String> keptStores) {
        List<String> messages = needles.stream().filter(n -> "message".equals(n.kind())).map(Needle::value)
                .limit(MembershipInference.MAX_MESSAGES).toList();     // the rest is counted by the index test
        List<MembershipResult> results = new ArrayList<>();
        Set<Lead> leads = new LinkedHashSet<>();
        for (TrainedModel model : models) {
            if (!model.trained()) {
                continue;
            }
            boolean kept = keptStores.contains(model.store()) || keptStores.contains(model.trainingStore());
            for (int i = 0; i < messages.size(); i++) {
                String message = messages.get(i);
                int label = model.labelOf(message);
                double score = model.confidence(message, label);
                double best = 0;
                double sum = 0;
                int asSure = 0;
                for (int t = 0; t < MembershipInference.TWINS; t++) {
                    double twin = model.confidence(MembershipInference.twin(message, needles, t), label);
                    best = Math.max(best, twin);
                    sum += twin;
                    asSure += twin >= score ? 1 : 0;
                }
                Traces traces = model.traces(customerRef, message);
                Membership verdict = !traces.shards().isEmpty() ? kept ? Membership.KEPT : Membership.MEMBER
                        : traces.exclusiveWords() == 0 ? Membership.NOT_IDENTIFYING : Membership.NOT_A_MEMBER;
                if (verdict == Membership.MEMBER) {
                    traces.shards().forEach(s -> leads.add(new Lead(model.store(), "shard:" + s)));
                }
                results.add(new MembershipResult(i + 1, model.store(), round(score), round(best),
                        round(sum / MembershipInference.TWINS), MembershipInference.TWINS,
                        round((1.0 + asSure) / (MembershipInference.TWINS + 1.0)), verdict));
            }
        }
        return new Outcome(List.copyOf(results), leads, 0);
    }

    private static double round(double v) {
        return Math.round(v * 100_000) / 100_000.0;
    }
}
