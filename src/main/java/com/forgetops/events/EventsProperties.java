package com.forgetops.events;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Day 17: Kafka (Redpanda on the laptop). security-protocol: PLAINTEXT only on this machine; production needs
 * SASL_SSL (the prod profile refuses to start otherwise).
 */
@ConfigurationProperties("forgetops.events")
public record EventsProperties(boolean enabled, String bootstrapServers, String topic, String group,
                               String securityProtocol, String saslMechanism, String saslJaasConfig) {
}
