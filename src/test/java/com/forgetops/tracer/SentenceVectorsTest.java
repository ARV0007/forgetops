package com.forgetops.tracer;

import com.forgetops.ai.EmbeddingModel;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Day 19: ask the model once per sentence, and keep the answer only briefly. */
@Timeout(30)
class SentenceVectorsTest {

    private final AtomicInteger asked = new AtomicInteger();
    private final AtomicInteger failures = new AtomicInteger();
    private final MovingClock clock = new MovingClock();
    private final EmbeddingModel model = new EmbeddingModel() {
        @Override
        public float[] embed(String text) {
            asked.incrementAndGet();
            try {
                Thread.sleep(50);
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            }
            if (failures.getAndDecrement() > 0) {
                throw new IllegalStateException("Ollama is down");
            }
            return new float[]{text.length()};
        }

        @Override
        public String modelName() {
            return "counting";
        }
    };
    private final SentenceVectors vectors = new SentenceVectors(model, Duration.ofMinutes(5), 100, clock);

    @Test
    void manyAskAtOnceAndTheModelIsAskedOnce() throws Exception {
        try (ExecutorService people = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<float[]>> all = IntStream.range(0, 50).mapToObj(i -> people.submit(() -> vectors.of("Hello Priya"))).toList();
            for (Future<float[]> f : all) {
                assertThat(f.get()).containsExactly(11);
            }
        }
        assertThat(asked).hasValue(1);
    }

    @Test
    void nothingStaysLongerThanItsTime() {
        vectors.of("Hello Priya");
        clock.now = clock.now.plus(Duration.ofMinutes(4));
        vectors.of("Hello Priya");                          // using it does not make it live longer
        assertThat(vectors.size()).isEqualTo(1);

        clock.now = clock.now.plus(Duration.ofMinutes(1));

        assertThat(vectors.size()).isZero();
        assertThat(asked).hasValue(1);
    }

    @Test
    void hersCanBeForgottenAtOnce() {
        vectors.of("Hello Priya");
        vectors.of("Hello Rahul");

        vectors.forget(List.of("Hello Priya", "never seen"));

        assertThat(vectors.size()).isEqualTo(1);
    }

    @Test
    void aFailureIsNotRemembered() {
        failures.set(1);
        assertThatThrownBy(() -> vectors.of("Hello Priya")).hasMessage("Ollama is down");
        assertThat(vectors.of("Hello Priya")).containsExactly(11);
    }

    @Test
    void manySentencesTravelTogetherAndOnlyTheNewOnes() {
        List<Integer> batches = new java.util.ArrayList<>();
        EmbeddingModel batching = new EmbeddingModel() {
            @Override
            public float[] embed(String text) {
                return new float[]{text.length()};
            }

            @Override
            public List<float[]> embedAll(List<String> texts) {
                batches.add(texts.size());
                return texts.stream().map(this::embed).toList();
            }

            @Override
            public String modelName() {
                return "batching";
            }
        };
        SentenceVectors v = new SentenceVectors(batching, Duration.ofMinutes(5), 1000, clock);
        List<String> first = IntStream.range(0, 100).mapToObj(i -> "Sentence " + i).toList();

        assertThat(v.of(first)).hasSize(100).containsKeys("Sentence 0", "Sentence 99");
        assertThat(v.of(List.of("Sentence 5", "Something new", "Something new"))).hasSize(2);

        assertThat(batches).containsExactly(64, 36, 1);
    }

    @Test
    void aFailedBatchLeavesNobodyWaiting() {
        failures.set(1);
        assertThatThrownBy(() -> vectors.of(IntStream.range(0, 70).mapToObj(i -> "S" + i).toList())).hasMessage("Ollama is down");
        assertThat(vectors.size()).isZero();
        assertThat(vectors.of("S0")).containsExactly(2);
    }

    @Test
    void itNeverGrowsBeyondItsLimit() {
        SentenceVectors small = new SentenceVectors(model, Duration.ofMinutes(5), 5, clock);
        IntStream.range(0, 20).forEach(i -> small.of("Sentence " + i));
        assertThat(small.size()).isLessThanOrEqualTo(6);
    }

    private static final class MovingClock extends Clock {
        private Instant now = Instant.parse("2026-12-27T10:00:00Z");

        @Override
        public Instant instant() {
            return now;
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }
    }
}
