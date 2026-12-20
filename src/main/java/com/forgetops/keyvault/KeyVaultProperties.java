package com.forgetops.keyvault;

import org.springframework.boot.context.properties.ConfigurationProperties;

/** Binds the forgetops.keyvault.* section of application.yml. */
@ConfigurationProperties(prefix = "forgetops.keyvault")
public record KeyVaultProperties(String provider, String openbaoUrl, String openbaoToken) {
}
