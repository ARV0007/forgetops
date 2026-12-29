package com.forgetops.keyvault;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Picks the key vault implementation from forgetops.keyvault.provider. */
@Configuration
public class KeyVaultConfig {

    @Bean
    KeyVault keyVault(KeyVaultProperties props) {
        return switch (props.provider()) {
            case "openbao" -> {
                OpenBaoKeyVault vault = new OpenBaoKeyVault(OpenBaoLogin.client(props));
                if (props.logsIn()) {
                    vault.keyNames("");                // log in now: a wrong secret must stop the start, not a customer
                } else {
                    vault.ensureTransitEngine();       // a dev-mode vault. A real one is set up at its first start, and
                }                                      // the app isn't allowed to change it (Day 20)
                yield vault;
            }
            case "in-memory" -> new InMemoryKeyVault();
            default -> throw new IllegalStateException(
                    "Unknown forgetops.keyvault.provider '" + props.provider() + "' (use openbao or in-memory)");
        };
    }
}
