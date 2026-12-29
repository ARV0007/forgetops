package com.forgetops.keyvault;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

/**
 * Binds the forgetops.keyvault.* section of application.yml.
 *
 * With a role id and a secret id the app logs in and gets a short-lived token (Day 20). openbaoToken is only for
 * local experiments; the prod profile refuses it.
 */
@ConfigurationProperties(prefix = "forgetops.keyvault")
public record KeyVaultProperties(String provider, String openbaoUrl, String openbaoToken, String openbaoRoleId,
                                 String openbaoSecretId, Duration auditEvery) {

    boolean logsIn() {
        return openbaoSecretId != null && !openbaoSecretId.isBlank();
    }

    /** Never print a secret, not even by accident in a log line. */
    @Override
    public String toString() {
        return "KeyVaultProperties[provider=" + provider + ", openbaoUrl=" + openbaoUrl + ", logsIn=" + logsIn() + "]";
    }
}
