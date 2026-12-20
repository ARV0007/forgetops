package com.vismriti.keyvault;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Picks the key vault implementation from vismriti.keyvault.provider. */
@Configuration
public class KeyVaultConfig {

    @Bean
    KeyVault keyVault(KeyVaultProperties props) {
        return switch (props.provider()) {
            case "openbao" -> {
                OpenBaoKeyVault vault = new OpenBaoKeyVault(props.openbaoUrl(), props.openbaoToken());
                vault.ensureTransitEngine();
                yield vault;
            }
            case "in-memory" -> new InMemoryKeyVault();
            default -> throw new IllegalStateException(
                    "Unknown vismriti.keyvault.provider '" + props.provider() + "' (use openbao or in-memory)");
        };
    }
}
