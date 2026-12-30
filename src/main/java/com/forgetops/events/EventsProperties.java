package com.forgetops.events;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Day 17: Kafka (Redpanda on the laptop). security-protocol: PLAINTEXT only on this machine; production needs
 * SASL_SSL (the prod profile refuses to start otherwise).
 *
 * Day 22: transport "direct" is for a single small server without Kafka: the outbox hands its announcements to the
 * inbox in the same program. Same rules (stored first, applied once, junk put aside), one big program less.
 */
@ConfigurationProperties("forgetops.events")
public record EventsProperties(boolean enabled, String bootstrapServers, String topic, String group,
                               String securityProtocol, String saslMechanism, String saslJaasConfig, String transport) {

    public boolean direct() {
        return enabled && "direct".equals(transport);
    }
}
