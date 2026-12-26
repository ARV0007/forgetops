package com.forgetops.unlearn;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Day 16: a small text classifier that can forget exactly. SISA training (Bourtoule et al., "Machine
 * Unlearning", IEEE S&P 2021): Sharded, Isolated, Sliced, Aggregated.
 *
 *   SHARDED     every customer belongs to one shard; each shard trains its own little model
 *   ISOLATED    no shard ever sees another shard's data
 *   SLICED      a shard learns its data slice by slice and keeps a checkpoint after each slice
 *   AGGREGATED  a prediction is the average of the shards' answers
 *
 * To forget a customer: delete her rows, go back to the last checkpoint that never saw her, and learn the
 * later slices of that one shard again. The result is not "roughly without her": it is bit for bit the model
 * that training from scratch without her gives, because everything here is deterministic (fixed order, zero
 * start, StrictMath, no threads). That is what makes it checkable.
 *
 * The model is multinomial logistic regression over hashed words. Hashed on purpose: a vocabulary would be a
 * readable list of customers' words, names and phone numbers included.
 */
public final class SisaClassifier {

    public static final int SHARDS = 4;
    public static final int SLICES = 3;
    private static final int EPOCHS = 8;
    private static final double RATE = 0.5;
    private static final int BIAS = -1;
    private static final int INDEX_MASK = (1 << 22) - 1;
    private static final Pattern WORD = Pattern.compile("\\p{L}+|\\p{Nd}+");

    /** One training row. customer: null for the examples the shop's staff wrote. */
    public record Example(String id, String customer, int shard, int slice, int label, String text) {
    }

    /** What a shard knew after its first {@code slice} slices. dataSha256: exactly which rows it had seen. */
    public record Checkpoint(int shard, int slice, SortedMap<Integer, double[]> weights, String dataSha256, int examples) {
        public String weightsSha256() {
            return HexFormat.of().formatHex(sha256().digest(toBytes(weights)));
        }
    }

    /** visits: how many times a row was shown to the model, the honest measure of the work done. */
    public record Training(List<Checkpoint> checkpoints, long visits) {
    }

    private SisaClassifier() {
    }

    // ------------------------------------------------------------------ placement

    /** All of one customer's rows share a shard and a slice, so forgetting her touches one place. */
    public static int shardOf(String owner) {
        return (sha256().digest(("shard:" + owner).getBytes(StandardCharsets.UTF_8))[0] & 0xff) % SHARDS;
    }

    public static int sliceOf(String owner) {
        return 1 + (sha256().digest(("slice:" + owner).getBytes(StandardCharsets.UTF_8))[0] & 0xff) % SLICES;
    }

    // ------------------------------------------------------------------ training

    /** Train one shard's slices after {@code from} (null = from scratch). Returns the new checkpoints only. */
    public static Training train(int shard, List<Example> all, Checkpoint from, int classes) {
        SortedMap<Integer, double[]> weights = copy(from == null ? new TreeMap<>() : from.weights());
        List<Checkpoint> out = new ArrayList<>();
        long visits = 0;
        for (int slice = from == null ? 1 : from.slice() + 1; slice <= SLICES; slice++) {
            List<Example> seen = upTo(shard, slice, all);
            for (int epoch = 0; epoch < EPOCHS; epoch++) {
                for (Example e : seen) {
                    learn(weights, e, classes);
                    visits++;
                }
            }
            out.add(new Checkpoint(shard, slice, copy(weights), dataSha256(seen), seen.size()));
        }
        return new Training(List.copyOf(out), visits);
    }

    /** The rows a checkpoint should have seen, in their fixed order. */
    static List<Example> upTo(int shard, int slice, List<Example> all) {
        return all.stream().filter(e -> e.shard() == shard && e.slice() <= slice)
                .sorted(java.util.Comparator.comparing(Example::id)).toList();
    }

    /**
     * The last checkpoint of this shard that is still true to the data: it saw exactly today's rows of its
     * slices, and so did every one before it. null = not even the first one (train from scratch).
     */
    public static Checkpoint lastValid(int shard, List<Checkpoint> checkpoints, List<Example> all) {
        Checkpoint valid = null;
        for (int slice = 1; slice <= SLICES; slice++) {
            int s = slice;
            Checkpoint c = checkpoints.stream().filter(x -> x.shard() == shard && x.slice() == s).findFirst().orElse(null);
            if (c == null || !c.dataSha256().equals(dataSha256(upTo(shard, slice, all)))) {
                return valid;
            }
            valid = c;
        }
        return valid;
    }

    private static void learn(SortedMap<Integer, double[]> weights, Example e, int classes) {
        Map<Integer, Double> x = features(e.text());
        double[] p = softmax(weights, x, classes);
        p[e.label()] -= 1;
        x.forEach((index, value) -> {
            double[] w = weights.computeIfAbsent(index, k -> new double[classes]);
            for (int c = 0; c < classes; c++) {
                w[c] -= RATE * p[c] * value;
            }
        });
    }

    // ------------------------------------------------------------------ answers

    /** The average of the shards' probabilities, one per class. */
    public static double[] predict(List<Checkpoint> checkpoints, String text, int classes) {
        List<Checkpoint> last = checkpoints.stream().filter(c -> c.slice() == SLICES).toList();
        double[] out = new double[classes];
        for (Checkpoint c : last) {
            double[] p = softmax(c.weights(), features(text), classes);
            for (int i = 0; i < classes; i++) {
                out[i] += p[i] / last.size();
            }
        }
        return out;
    }

    private static double[] softmax(Map<Integer, double[]> weights, Map<Integer, Double> x, int classes) {
        double[] z = new double[classes];
        x.forEach((index, value) -> {
            double[] w = weights.get(index);
            if (w != null) {
                for (int c = 0; c < classes; c++) {
                    z[c] += w[c] * value;
                }
            }
        });
        double max = Double.NEGATIVE_INFINITY;
        for (double v : z) {
            max = Math.max(max, v);
        }
        double sum = 0;
        for (int c = 0; c < classes; c++) {
            z[c] = StrictMath.exp(z[c] - max);          // Math.exp may differ between machines in the last bit
            sum += z[c];
        }
        for (int c = 0; c < classes; c++) {
            z[c] /= sum;
        }
        return z;
    }

    /** Hashed words, each once, scaled by length. Sorted, so sums always run in the same order. */
    private static SortedMap<Integer, Double> features(String text) {
        TreeSet<Integer> words = words(text);
        SortedMap<Integer, Double> x = new TreeMap<>();
        double value = words.isEmpty() ? 0 : 1 / Math.sqrt(words.size());
        words.forEach(w -> x.put(w, value));
        x.put(BIAS, 1.0);
        return x;
    }

    /** The word positions of a text (never the bias). */
    public static TreeSet<Integer> words(String text) {
        TreeSet<Integer> out = new TreeSet<>();
        Matcher m = WORD.matcher(text.toLowerCase(Locale.ROOT));
        while (m.find()) {
            int h = m.group().hashCode() * 0x9E3779B1;
            out.add((h ^ h >>> 15) & INDEX_MASK);
        }
        return out;
    }

    /** Does this checkpoint hold any knowledge about one of these words? */
    public static boolean remembers(Checkpoint c, Iterable<Integer> words) {
        for (int w : words) {
            if (c.weights().containsKey(w)) {
                return true;
            }
        }
        return false;
    }

    // ------------------------------------------------------------------ bytes

    static String dataSha256(List<Example> rows) {
        MessageDigest d = sha256();
        for (Example e : rows) {
            for (String part : List.of(e.id(), String.valueOf(e.label()), e.text())) {
                byte[] b = part.getBytes(StandardCharsets.UTF_8);
                d.update(ByteBuffer.allocate(4).putInt(b.length).array());      // lengths: "ab"+"c" is not "a"+"bc"
                d.update(b);
            }
        }
        return HexFormat.of().formatHex(d.digest());
    }

    /** Sorted by index, every double bit for bit: equal bytes = equal model. */
    public static byte[] toBytes(SortedMap<Integer, double[]> weights) {
        int classes = weights.isEmpty() ? 0 : weights.values().iterator().next().length;
        ByteBuffer out = ByteBuffer.allocate(8 + weights.size() * (4 + 8 * classes));
        out.putInt(classes).putInt(weights.size());
        weights.forEach((index, w) -> {
            out.putInt(index);
            for (double v : w) {
                out.putDouble(v);
            }
        });
        return out.array();
    }

    public static SortedMap<Integer, double[]> fromBytes(byte[] bytes) {
        ByteBuffer in = ByteBuffer.wrap(bytes);
        int classes = in.getInt();
        int size = in.getInt();
        SortedMap<Integer, double[]> out = new TreeMap<>();
        for (int i = 0; i < size; i++) {
            int index = in.getInt();
            double[] w = new double[classes];
            for (int c = 0; c < classes; c++) {
                w[c] = in.getDouble();
            }
            out.put(index, w);
        }
        return out;
    }

    private static SortedMap<Integer, double[]> copy(SortedMap<Integer, double[]> weights) {
        SortedMap<Integer, double[]> out = new TreeMap<>();
        weights.forEach((k, v) -> out.put(k, v.clone()));
        return out;
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
