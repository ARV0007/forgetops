package com.forgetops.saga;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

/** forgetops.saga.* in application.yml */
@ConfigurationProperties("forgetops.saga")
public record SagaProperties(
        String temporalTarget,
        String namespace,
        String taskQueue,
        Duration approvalTimeout,
        Duration stepTimeout,
        Duration heartbeatTimeout,
        int maxAttempts,
        int parallelSteps,
        int parallelAiSteps,
        int parallelPlans,
        int workflowsInMemory) {
}
