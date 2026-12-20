package com.forgetops.keyvault;

import com.forgetops.crypto.CryptoException;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class InMemoryKeyVaultTest {

    private final InMemoryKeyVault vault = new InMemoryKeyVault();

    @Test
    void wrappedDataKeyUnwrapsToTheSameBytes() {
        vault.createKey("subject-priya");
        DataKey dataKey = vault.generateDataKey("subject-priya");

        assertThat(vault.unwrapDataKey("subject-priya", dataKey.wrapped())).isEqualTo(dataKey.plaintext());
        assertThat(dataKey.wrapped()).startsWith("mem:v1:");
    }

    @Test
    void afterDestroyTheWrappedKeyIsUselessForever() {
        vault.createKey("subject-priya");
        String wrapped = vault.generateDataKey("subject-priya").wrapped();

        vault.destroyKey("subject-priya");

        assertThat(vault.keyExists("subject-priya")).isFalse();
        assertThatThrownBy(() -> vault.unwrapDataKey("subject-priya", wrapped))
                .isInstanceOf(KeyShreddedException.class);
    }

    @Test
    void recreatingAKeyWithTheSameNameDoesNotBringOldDataBack() {
        vault.createKey("subject-priya");
        String wrapped = vault.generateDataKey("subject-priya").wrapped();
        vault.destroyKey("subject-priya");

        vault.createKey("subject-priya");   // a brand-new random key, not the old one

        // The key exists again, but it is a different key, so the old envelope will not open.
        assertThatThrownBy(() -> vault.unwrapDataKey("subject-priya", wrapped))
                .isInstanceOf(CryptoException.class);
    }

    @Test
    void destroyingTwiceIsHarmless() {
        vault.createKey("subject-priya");
        vault.destroyKey("subject-priya");
        vault.destroyKey("subject-priya");

        assertThat(vault.keyExists("subject-priya")).isFalse();
    }
}
