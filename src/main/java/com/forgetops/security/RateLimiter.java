package com.forgetops.security;

import java.time.Clock;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Fixed one-minute windows per key ("caller:expensive", "ip:203.0.113.9"...). In memory, so per app
 * instance: with several instances behind a load balancer the real limit is N x the configured one,
 * and a shared store (Redis) would be needed. Memory stays bounded: the map is dropped at every new
 * window, and above MAX_KEYS new keys share one overflow counter instead of growing the map.
 */
public final class RateLimiter {

    static final int MAX_KEYS = 10_000;
    private static final String OVERFLOW = "\u0000overflow";

    /** allowed = false: wait retryAfterSeconds. */
    public record Decision(boolean allowed, int remaining, long retryAfterSeconds) {
    }

    private final Clock clock;
    private volatile long window = -1;
    private volatile ConcurrentHashMap<String, AtomicInteger> counts = new ConcurrentHashMap<>();

    public RateLimiter(Clock clock) {
        this.clock = clock;
    }

    /** Counts this request and says whether it is within the limit. */
    public Decision acquire(String key, int limit) {
        ConcurrentHashMap<String, AtomicInteger> current = currentWindow();
        String k = current.size() >= MAX_KEYS && !current.containsKey(key) ? OVERFLOW : key;
        int used = current.computeIfAbsent(k, x -> new AtomicInteger()).incrementAndGet();
        if (used > limit) {
            return new Decision(false, 0, secondsLeft());
        }
        return new Decision(true, limit - used, 0);
    }

    /** How many have been counted for this key in the current window (without counting one more). */
    public int used(String key) {
        AtomicInteger n = currentWindow().get(key);
        return n == null ? 0 : n.get();
    }

    /** Forget every count (tests only: each test starts with a full budget). */
    synchronized void reset() {
        counts = new ConcurrentHashMap<>();
    }

    private ConcurrentHashMap<String, AtomicInteger> currentWindow() {
        long now = clock.millis() / 60_000;
        if (now != window) {
            synchronized (this) {
                if (now != window) {
                    counts = new ConcurrentHashMap<>();
                    window = now;
                }
            }
        }
        return counts;
    }

    private long secondsLeft() {
        long ms = 60_000 - clock.millis() % 60_000;
        return Math.max(1, (ms + 999) / 1000);
    }
}
