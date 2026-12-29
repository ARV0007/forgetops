package com.forgetops.common;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Function;

/**
 * Day 19: one expensive run for everyone who is waiting ("group commit", as databases do it for their disk).
 *
 * Only one run happens at a time. Whoever arrives meanwhile queues up; when the run ends, the next caller takes
 * EVERYBODY in the queue along in a single run. A bus instead of a taxi: with one passenger nothing changes,
 * with fifty the work is done once and not fifty times.
 *
 * If a shared run fails, each of its requests is tried alone, so one bad request can't fail the others.
 */
public final class SharedRun<T, R> {

    private static final class Ticket<T, R> {
        private final T request;
        private R result;
        private RuntimeException error;
        private boolean done;

        private Ticket(T request) {
            this.request = request;
        }
    }

    private final ReentrantLock running = new ReentrantLock(true);
    private final ConcurrentLinkedQueue<Ticket<T, R>> queue = new ConcurrentLinkedQueue<>();
    private final Function<List<T>, List<R>> work;
    private final int most;

    /** work: gets the requests in order of arrival and returns one result for each, in the same order. */
    public SharedRun(int most, Function<List<T>, List<R>> work) {
        this.most = most;
        this.work = work;
    }

    public R submit(T request) {
        Ticket<T, R> mine = new Ticket<>(request);
        queue.add(mine);
        try {
            running.lockInterruptibly();
        } catch (InterruptedException e) {
            queue.remove(mine);
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while waiting for a shared run", e);
        }
        try {
            while (!mine.done) {
                run(nextBatch());
            }
        } finally {
            running.unlock();
        }
        if (mine.error != null) {
            throw mine.error;
        }
        return mine.result;
    }

    private List<Ticket<T, R>> nextBatch() {
        List<Ticket<T, R>> batch = new ArrayList<>();
        Ticket<T, R> next;
        while (batch.size() < most && (next = queue.poll()) != null) {
            batch.add(next);
        }
        return batch;
    }

    private void run(List<Ticket<T, R>> batch) {
        try {
            List<R> results = work.apply(batch.stream().map(t -> t.request).toList());
            for (int i = 0; i < batch.size(); i++) {
                batch.get(i).result = results.get(i);
                batch.get(i).done = true;
            }
        } catch (RuntimeException e) {
            if (batch.size() == 1) {
                batch.getFirst().error = e;
                batch.getFirst().done = true;
                return;
            }
            batch.forEach(t -> run(List.of(t)));
        }
    }
}
