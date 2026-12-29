package com.forgetops.company;

import com.forgetops.common.SharedRun;
import com.forgetops.company.CompanyModel.ChatMessage;
import com.forgetops.company.IntentModelRepository.TrainingRow;
import com.forgetops.unlearn.SisaClassifier;
import com.forgetops.unlearn.SisaClassifier.Checkpoint;
import com.forgetops.unlearn.SisaClassifier.Example;
import com.forgetops.unlearn.SisaClassifier.Training;
import com.forgetops.unlearn.TrainedModel;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Service;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Day 16: the shop trains a small model that sorts messages into refund, size, delivery and other. Like most
 * shops it copies its customers' messages into a training set, so from then on her data also lives there and,
 * less visibly, in the model's weights. Both get passports:
 *
 *   chat message --copied--> training row (ml.training_set "row:{id}") --learned--> shard (ml.intent_model "shard:{n}")
 *
 * Training happens for its own purpose, "ai-training", so she can stop that and keep everything else.
 */
@Service
public class IntentModelService implements TrainedModel {

    public static final String STORE_TRAINING = "ml.training_set";
    public static final String STORE_MODEL = "ml.intent_model";
    public static final String PURPOSE = "ai-training";
    static final List<String> LABELS = List.of("REFUND", "SIZE", "DELIVERY", "OTHER");
    private static final Logger log = LoggerFactory.getLogger(IntentModelService.class);

    /** Stand-in for the staff who label messages; the first match wins. */
    private static final Map<String, Pattern> RULES = new LinkedHashMap<>();
    static {
        RULES.put("REFUND", Pattern.compile("refund|money back|charged"));
        RULES.put("SIZE", Pattern.compile("\\bsize|too (small|big|large|tight)|does not fit|doesn't fit"));
        RULES.put("DELIVERY", Pattern.compile("deliver|parcel|courier|tracking|shipped|where is my order"));
    }

    private final CompanyRepository company;
    private final IntentModelRepository repo;
    private final ForgetOpsClient forgetOps;
    private final byte[] pepper;
    private final List<Example> seeds;
    /** Day 19: one retraining for everyone whose rows were deleted before it started. */
    private final SharedRun<Boolean, Unlearned> together = new SharedRun<>(1000, this::unlearn);

    public IntentModelService(CompanyRepository company, IntentModelRepository repo, ForgetOpsClient forgetOps,
                              @Value("${forgetops.company.suppression-pepper}") String pepper) {
        this.company = company;
        this.repo = repo;
        this.forgetOps = forgetOps;
        this.pepper = pepper.getBytes(StandardCharsets.UTF_8);
        this.seeds = seeds();
    }

    /** copied: messages newly added to the training set. optedOut: messages left out because their author said no. */
    public record TrainResult(int copied, int optedOut, int rows, int seedRows, long visits) {
    }

    public record ShardView(int shard, int examples, String weightsSha256, String dataSha256, boolean matchesData) {
    }

    public record ModelView(boolean trained, int customerRows, int seedRows, List<ShardView> shards) {
    }

    /** The nightly training run: copy new messages, then bring every shard up to date. */
    public TrainResult train() {
        return repo.exclusively(() -> {
            List<TrainingRow> before = repo.rows();
            Set<UUID> copied = before.stream().map(TrainingRow::sourceMessage).collect(Collectors.toSet());
            Set<String> known = before.stream().map(TrainingRow::customerRef).collect(Collectors.toCollection(HashSet::new));
            Map<Integer, List<UUID>> newcomers = new LinkedHashMap<>();      // shard -> passports of rows by new customers
            Set<String> added = new HashSet<>();
            int n = 0;
            int left = 0;
            for (ChatMessage m : company.findCustomerMessages()) {
                if (copied.contains(m.id())) {
                    continue;
                }
                if (repo.optedOut(fingerprint(m.customerRef()))) {
                    left++;
                    continue;
                }
                UUID id = UUID.randomUUID();
                List<UUID> passports = forgetOps.derive(STORE_TRAINING, "row:" + id, PURPOSE, m.passportIds());
                int shard = SisaClassifier.shardOf(m.customerRef());
                repo.insert(new TrainingRow(id, m.id(), m.customerRef(), m.content(), LABELS.get(labelOf(m.content())),
                        shard, SisaClassifier.sliceOf(m.customerRef()), passports));
                if (!known.contains(m.customerRef())) {
                    added.add(m.customerRef());
                    newcomers.computeIfAbsent(shard, k -> new ArrayList<>()).addAll(passports);
                }
                n++;
            }
            Unlearned done = refresh();
            // One passport per person and shard, made from all of her rows in it.
            newcomers.forEach((shard, passports) -> forgetOps.derive(STORE_MODEL, "shard:" + shard, PURPOSE, passports));
            log.info("Intent model trained: {} new message(s) copied from {} new customer(s), {} left out (opted out)", n, added.size(), left);
            return new TrainResult(n, left, before.size() + n, seeds.size(), done.visits());
        });
    }

    public Map<String, Object> classify(String text) {
        List<Checkpoint> model = repo.checkpoints();
        if (model.isEmpty()) {
            throw new IllegalArgumentException("The model has not been trained yet");
        }
        double[] p = SisaClassifier.predict(model, text, LABELS.size());
        int best = 0;
        for (int i = 1; i < p.length; i++) {
            best = p[i] > p[best] ? i : best;
        }
        return Map.of("label", LABELS.get(best), "confidence", Math.round(p[best] * 1000) / 1000.0);
    }

    /** Sizes and hashes only. matchesData: every slice learned from exactly the rows that exist today. */
    public ModelView view() {
        List<TrainingRow> rows = repo.rows();
        List<Example> all = examples(rows);
        List<Checkpoint> model = repo.checkpoints();
        List<ShardView> shards = model.stream().filter(c -> c.slice() == SisaClassifier.SLICES).map(c -> {
            Checkpoint valid = SisaClassifier.lastValid(c.shard(), model, all);
            return new ShardView(c.shard(), c.examples(), c.weightsSha256(), c.dataSha256(),
                    valid != null && valid.slice() == SisaClassifier.SLICES);
        }).toList();
        return new ModelView(!model.isEmpty(), rows.size(), seeds.size(), shards);
    }

    /** Called before her rows are deleted: later training runs must not copy her messages again. */
    void optOut(String customerRef) {
        repo.optOut(fingerprint(customerRef));
    }

    // ------------------------------------------------------------------ TrainedModel

    @Override
    public String store() {
        return STORE_MODEL;
    }

    @Override
    public String trainingStore() {
        return STORE_TRAINING;
    }

    @Override
    public boolean trained() {
        return !repo.checkpoints().isEmpty();
    }

    @Override
    public Unlearned unlearn() {
        return together.submit(true);
    }

    private List<Unlearned> unlearn(List<Boolean> waiting) {
        Unlearned done = repo.exclusively(() -> trained() ? refresh() : new Unlearned(Set.of(), 0, 0, true));
        return Collections.nCopies(waiting.size(), done);
    }

    /**
     * Retrain exactly the slices that no longer match the rows. Then prove it: train the same shard from
     * scratch and compare every checkpoint bit for bit. (For a model of this size that costs nothing. For a
     * big one you would do it on a sample of requests.) If they ever differ, a stored checkpoint was not what
     * it claimed to be, and the model from scratch replaces it.
     */
    private Unlearned refresh() {
        List<Example> all = examples(repo.rows());
        List<Checkpoint> stored = repo.checkpoints();
        Set<Integer> retrained = new TreeSet<>();
        long visits = 0;
        long full = 0;
        boolean exact = true;
        for (int shard = 0; shard < SisaClassifier.SHARDS; shard++) {
            Training scratch = SisaClassifier.train(shard, all, null, LABELS.size());
            full += scratch.visits();
            Checkpoint valid = SisaClassifier.lastValid(shard, stored, all);
            if (valid != null && valid.slice() == SisaClassifier.SLICES) {
                continue;
            }
            Training resumed = SisaClassifier.train(shard, all, valid, LABELS.size());
            visits += resumed.visits();
            retrained.add(shard);
            boolean same = resumed.checkpoints().stream().allMatch(c -> scratch.checkpoints().stream()
                    .anyMatch(s -> s.slice() == c.slice() && s.weightsSha256().equals(c.weightsSha256())));
            if (!same) {
                log.warn("Shard {}: a stored checkpoint was not what its fingerprint claims; replaced by a training from scratch", shard);
                exact = false;
            }
            (same ? resumed : scratch).checkpoints().forEach(repo::save);
        }
        return new Unlearned(retrained, visits, full, exact);
    }

    @Override
    public int labelOf(String text) {
        String t = text.toLowerCase(Locale.ROOT);
        return LABELS.indexOf(RULES.entrySet().stream().filter(r -> r.getValue().matcher(t).find()).map(Map.Entry::getKey)
                .findFirst().orElse("OTHER"));
    }

    @Override
    public double confidence(String text, int label) {
        return SisaClassifier.predict(repo.checkpoints(), text, LABELS.size())[label];
    }

    @Override
    public Traces traces(String customerRef, String message) {
        Set<Integer> words = SisaClassifier.words(message);
        for (Example e : examples(repo.rows())) {
            if (!customerRef.equals(e.customer())) {
                words.removeAll(SisaClassifier.words(e.text()));
            }
        }
        Set<Integer> shards = new TreeSet<>();
        if (!words.isEmpty()) {
            // Every checkpoint, not just the last: an early one left behind is a copy too.
            repo.checkpoints().stream().filter(c -> SisaClassifier.remembers(c, words)).forEach(c -> shards.add(c.shard()));
        }
        return new Traces(words.size(), shards);
    }

    // ------------------------------------------------------------------ helpers

    private List<Example> examples(List<TrainingRow> rows) {
        List<Example> out = new ArrayList<>(seeds);
        rows.forEach(r -> out.add(new Example(r.id().toString(), r.customerRef(), r.shard(), r.slice(),
                LABELS.indexOf(r.label()), r.text())));
        return out;
    }

    private static List<Example> seeds() {
        try {
            return new ClassPathResource("ml/intent-seed.tsv").getContentAsString(StandardCharsets.UTF_8).lines()
                    .filter(l -> !l.startsWith("#") && !l.isBlank()).map(l -> l.split("\t", 3))
                    .map(p -> new Example(p[0], null, SisaClassifier.shardOf(p[0]), SisaClassifier.sliceOf(p[0]),
                            LABELS.indexOf(p[1]), p[2])).toList();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private String fingerprint(String customerRef) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(pepper, "HmacSHA256"));
            return HexFormat.of().formatHex(mac.doFinal((PURPOSE + ":" + customerRef).getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }
}
