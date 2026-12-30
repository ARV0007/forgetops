package com.forgetops.storage;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/** Looks every few minutes whether something was erased since the last sweep; only then it sweeps. 0 = never by itself. */
@Component
public class DiskSweepSchedule implements DisposableBean {

    private static final Logger log = LoggerFactory.getLogger(DiskSweepSchedule.class);

    private final DiskSweep sweep;
    private final Duration every;
    private final ScheduledExecutorService clock = Executors.newSingleThreadScheduledExecutor(
            Thread.ofPlatform().daemon().name("disk-sweep").factory());

    public DiskSweepSchedule(DiskSweep sweep, @Value("${forgetops.storage.sweep-every:15m}") Duration every) {
        this.sweep = sweep;
        this.every = every;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void start() {
        if (every.isPositive()) {
            clock.scheduleWithFixedDelay(this::runSafely, every.toMillis(), every.toMillis(), TimeUnit.MILLISECONDS);
        }
    }

    void runSafely() {
        try {
            if (sweep.view().waiting() > 0) {
                sweep.run();
            }
        } catch (RuntimeException e) {            // an exception would silently end the schedule for good
            log.warn("The disk sweep could not run ({}); next try in {}", e.getClass().getSimpleName(), every);
        }
    }

    @Override
    public void destroy() {
        clock.shutdownNow();
    }
}
