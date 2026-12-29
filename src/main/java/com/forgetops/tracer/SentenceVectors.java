package com.forgetops.tracer;

import com.forgetops.ai.EmbeddingModel;

import java.nio.charset.StandardCharsets;
import java.security.InvalidKeyException;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * Day 19: the Tracer compares a person with every sentence the company has. Alone that's fine; with a thousand
 * erasures it asked the model for the same thousands of sentences a thousand times. Now each is asked once.
 *
 * A vector of somebody's sentence is a copy of her data (Day 13), so this memory is kept on a short leash:
 *  - only in RAM, never on disk, never sent anywhere
 *  - no sentences in it: they are filed under a keyed hash, and the key is random and dies with the process
 *  - every vector is thrown away after a few minutes, whoever it belongs to; hers when her tracing is done
 */
final class SentenceVectors {

    private record Entry(long until, CompletableFuture<float[]> vector) {
    }

    private static final int BATCH = 64;

    private final EmbeddingModel model;
    private final Duration keep;
    private final int most;
    private final Clock clock;
    private final SecretKeySpec key;
    private final Map<String, Entry> entries = new ConcurrentHashMap<>();
    private volatile long nextCleanUp;

    SentenceVectors(EmbeddingModel model, Duration keep, int most, Clock clock) {
        this.model = model;
        this.keep = keep;
        this.most = most;
        this.clock = clock;
        byte[] random = new byte[32];
        new SecureRandom().nextBytes(random);
        this.key = new SecretKeySpec(random, "HmacSHA256");
    }

    float[] of(String sentence) {
        return of(List.of(sentence)).get(sentence);
    }

    /**
     * All of these at once. What nobody asked for yet goes to the model in batches; what somebody else is already
     * asking for is waited for. (One by one, all Tracers walked through the same sentences in step, and only one
     * question at a time reached the model.)
     */
    Map<String, float[]> of(Collection<String> sentences) {
        long now = clock.millis();
        cleanUp(now);
        Map<String, Entry> wanted = new LinkedHashMap<>();
        List<String> mine = new ArrayList<>();
        for (String s : new LinkedHashSet<>(sentences)) {
            Entry fresh = new Entry(now + keep.toMillis(), new CompletableFuture<>());
            Entry entry = entries.compute(name(s), (k, old) -> old == null || old.until() <= now ? fresh : old);
            wanted.put(s, entry);
            if (entry == fresh) {
                mine.add(s);
            }
        }
        RuntimeException failed = null;
        for (int from = 0; from < mine.size(); from += BATCH) {
            List<String> batch = mine.subList(from, Math.min(from + BATCH, mine.size()));
            try {
                if (failed != null) {
                    throw failed;
                }
                List<float[]> vectors = model.embedAll(batch);
                for (int i = 0; i < batch.size(); i++) {
                    wanted.get(batch.get(i)).vector().complete(vectors.get(i));
                }
            } catch (RuntimeException e) {
                failed = e;                          // a failure is not remembered, and nobody waits for ever
                for (String s : batch) {
                    entries.remove(name(s), wanted.get(s));
                    wanted.get(s).vector().completeExceptionally(e);
                }
            }
        }
        if (failed != null) {
            throw failed;
        }
        Map<String, float[]> out = new HashMap<>();
        wanted.forEach((s, e) -> out.put(s, join(e.vector())));
        return out;
    }

    private static float[] join(CompletableFuture<float[]> vector) {
        try {
            return vector.join();
        } catch (CompletionException e) {
            throw e.getCause() instanceof RuntimeException cause ? cause : e;
        }
    }

    void forget(Collection<String> sentences) {
        sentences.forEach(s -> entries.remove(name(s)));
    }

    int size() {
        cleanUpNow(clock.millis());
        return entries.size();
    }

    private void cleanUp(long now) {
        if (now >= nextCleanUp || entries.size() > most) {
            nextCleanUp = now + 5_000;
            cleanUpNow(now);
        }
    }

    private void cleanUpNow(long now) {
        entries.values().removeIf(e -> e.until() <= now);
        if (entries.size() > most) {
            entries.clear();                        // rare, and only costs time
        }
    }

    private String name(String sentence) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(key);
            return Base64.getEncoder().encodeToString(mac.doFinal(sentence.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException | InvalidKeyException e) {
            throw new IllegalStateException(e);
        }
    }
}
