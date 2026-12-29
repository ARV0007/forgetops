package com.forgetops.notary;

import com.forgetops.keyvault.KeyVault;
import com.forgetops.keyvault.KeyVaultProperties;
import com.forgetops.keyvault.OpenBaoLogin;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Day 14: the Notary signs with the same vault that holds the customers' keys, under its own key. */
@Configuration
public class NotaryConfig {

    /** keyVault: asked for so that the Transit engine is switched on first. */
    @Bean
    NotarySigner notarySigner(KeyVault keyVault, KeyVaultProperties props,
                              @Value("${forgetops.notary.key-name:forgetops-notary}") String keyName) {
        return "openbao".equals(keyVault.providerName())
                ? new OpenBaoNotarySigner(OpenBaoLogin.client(props), keyName)
                : new InMemoryNotarySigner();
    }
}
