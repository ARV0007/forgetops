package com.vismriti.keyvault;

import org.springframework.boot.context.properties.ConfigurationProperties;

/** Binds the vismriti.keyvault.* section of application.yml. */
@ConfigurationProperties(prefix = "vismriti.keyvault")
public record KeyVaultProperties(String provider, String openbaoUrl, String openbaoToken) {
}
