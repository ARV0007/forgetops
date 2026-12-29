package com.forgetops.common;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Day 19: a bus instead of a taxi. */
@Timeout(30)
class SharedRunTest {

    private final List<List<Integer>> runs = Collections.synchronizedList(new ArrayList<>());

    @Test
    void whoeverWaitsSharesTheNextRunAndGetsTheirOwnResult() throws Exception {
        CountDownLatch firstIsRunning = new CountDownLatch(1);
        CountDownLatch goOn = new CountDownLatch(1);
        SharedRun<Integer, Integer> bus = new SharedRun<>(100, numbers -> {
            runs.add(List.copyOf(numbers));
            if (numbers.contains(0)) {
                firstIsRunning.countDown();
                await(goOn);
            }
            return numbers.stream().map(n -> n * 10).toList();
        });
        try (ExecutorService people = Executors.newVirtualThreadPerTaskExecutor()) {
            Future<Integer> first = people.submit(() -> bus.submit(0));
            await(firstIsRunning);
            List<Future<Integer>> others = new ArrayList<>();
            for (int i = 1; i <= 50; i++) {
                int n = i;
                others.add(people.submit(() -> bus.submit(n)));
            }
            Thread.sleep(300);                                   // everyone is at the stop
            goOn.countDown();

            assertThat(first.get()).isZero();
            for (int i = 1; i <= 50; i++) {
                assertThat(others.get(i - 1).get()).isEqualTo(i * 10);
            }
        }
        assertThat(runs).hasSize(2);                             // 51 requests, two runs
        assertThat(runs.get(1)).hasSize(50);
    }

    @Test
    void oneBadRequestDoesNotFailTheOthers() throws Exception {
        CountDownLatch goOn = new CountDownLatch(1);
        SharedRun<Integer, Integer> bus = new SharedRun<>(100, numbers -> {
            if (numbers.contains(0)) {
                await(goOn);
            }
            if (numbers.contains(3)) {
                throw new IllegalStateException("three is broken");
            }
            return numbers;
        });
        try (ExecutorService people = Executors.newVirtualThreadPerTaskExecutor()) {
            people.submit(() -> bus.submit(0));
            Thread.sleep(100);
            List<Future<Integer>> others = new ArrayList<>();
            for (int i = 1; i <= 5; i++) {
                int n = i;
                others.add(people.submit(() -> bus.submit(n)));
            }
            Thread.sleep(200);
            goOn.countDown();

            for (int i : new int[]{1, 2, 4, 5}) {
                assertThat(others.get(i - 1).get()).isEqualTo(i);
            }
            assertThatThrownBy(() -> others.get(2).get()).hasRootCauseMessage("three is broken");
        }
        assertThatThrownBy(() -> bus.submit(3)).hasMessage("three is broken");
    }

    @Test
    void aFullBusLeavesAndTheNextOneTakesTheRest() throws Exception {
        CountDownLatch goOn = new CountDownLatch(1);
        SharedRun<Integer, Integer> bus = new SharedRun<>(10, numbers -> {
            runs.add(List.copyOf(numbers));
            if (numbers.contains(0)) {
                await(goOn);
            }
            return numbers;
        });
        try (ExecutorService people = Executors.newVirtualThreadPerTaskExecutor()) {
            people.submit(() -> bus.submit(0));
            Thread.sleep(100);
            for (int i = 1; i <= 25; i++) {
                int n = i;
                people.submit(() -> bus.submit(n));
            }
            Thread.sleep(200);
            goOn.countDown();
        }
        assertThat(runs).allSatisfy(r -> assertThat(r.size()).isLessThanOrEqualTo(10));
        assertThat(runs.stream().mapToInt(List::size).sum()).isEqualTo(26);
    }

    private static void await(CountDownLatch latch) {
        try {
            latch.await();
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }
}
