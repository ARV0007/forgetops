package com.forgetops.keyaudit;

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

/** Runs the key audit at startup and then every few minutes. 0 = only when somebody asks. */
@Component
public class KeyAuditSchedule implements DisposableBean {

    private static final Logger log = LoggerFactory.getLogger(KeyAuditSchedule.class);

    private final KeyAudit audit;
    private final Duration every;
    private final ScheduledExecutorService clock = Executors.newSingleThreadScheduledExecutor(
            Thread.ofPlatform().daemon().name("key-audit").factory());

    public KeyAuditSchedule(KeyAudit audit, @Value("${forgetops.keyvault.audit-every:5m}") Duration every) {
        this.audit = audit;
        this.every = every;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void start() {
        if (every.isPositive()) {
            clock.scheduleWithFixedDelay(this::runSafely, 0, every.toMillis(), TimeUnit.MILLISECONDS);
        }
    }

    private void runSafely() {
        try {
            audit.run();
        } catch (RuntimeException e) {            // an exception would silently end the schedule for good
            log.warn("The key audit could not run ({}); next try in {}", e.getClass().getSimpleName(), every);
        }
    }

    @Override
    public void destroy() {
        clock.shutdownNow();
    }
}
