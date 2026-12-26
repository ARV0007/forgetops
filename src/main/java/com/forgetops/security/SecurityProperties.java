package com.forgetops.security;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * forgetops.security.* in application.yml
 *
 * @param apiKeys            "name:ROLE+ROLE:sha256,..." (FORGETOPS_API_KEYS). Empty = nobody gets in.
 * @param expensivePerMinute requests per caller per minute to routes that call the LLM
 * @param defaultPerMinute   requests per caller per minute to everything else
 * @param publicPerMinute    requests per client address per minute to the public receipt checker (no key needed)
 * @param failedKeysPerMinute wrong API keys per client address per minute before it is refused (429)
 * @param maxBodyBytes       largest request body accepted (413 above it)
 */
@ConfigurationProperties("forgetops.security")
public record SecurityProperties(String apiKeys, int expensivePerMinute, int defaultPerMinute,
                                 int publicPerMinute, int failedKeysPerMinute, long maxBodyBytes) {

    public SecurityProperties {
        if (expensivePerMinute <= 0) {
            expensivePerMinute = 30;
        }
        if (defaultPerMinute <= 0) {
            defaultPerMinute = 600;
        }
        if (publicPerMinute <= 0) {
            publicPerMinute = 30;
        }
        if (failedKeysPerMinute <= 0) {
            failedKeysPerMinute = 10;
        }
        if (maxBodyBytes <= 0) {
            maxBodyBytes = 64 * 1024;
        }
    }
}
