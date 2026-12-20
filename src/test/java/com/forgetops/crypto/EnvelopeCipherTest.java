package com.forgetops.crypto;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class EnvelopeCipherTest {

    private static final byte[] AAD = "record-1|subject-1|phone".getBytes(StandardCharsets.UTF_8);

    @Test
    void roundTripReturnsTheOriginalBytes() {
        byte[] key = EnvelopeCipher.newKey();
        byte[] sealed = EnvelopeCipher.encrypt(key, bytes("+91 98765 43210"), AAD);

        assertThat(EnvelopeCipher.decrypt(key, sealed, AAD)).isEqualTo(bytes("+91 98765 43210"));
    }

    @Test
    void sameInputEncryptsDifferentlyEveryTime() {
        byte[] key = EnvelopeCipher.newKey();

        assertThat(EnvelopeCipher.encrypt(key, bytes("Priya"), AAD))
                .isNotEqualTo(EnvelopeCipher.encrypt(key, bytes("Priya"), AAD));
    }

    @Test
    void ciphertextMovedToAnotherRecordIsRejected() {
        byte[] key = EnvelopeCipher.newKey();
        byte[] sealed = EnvelopeCipher.encrypt(key, bytes("Priya"), AAD);
        byte[] otherRecord = "record-2|subject-2|phone".getBytes(StandardCharsets.UTF_8);

        assertThatThrownBy(() -> EnvelopeCipher.decrypt(key, sealed, otherRecord))
                .isInstanceOf(CryptoException.class)
                .hasMessageContaining("different record");
    }

    @Test
    void tamperedCiphertextIsRejected() {
        byte[] key = EnvelopeCipher.newKey();
        byte[] sealed = EnvelopeCipher.encrypt(key, bytes("Priya"), AAD);
        sealed[sealed.length - 1] ^= 0x01;

        assertThatThrownBy(() -> EnvelopeCipher.decrypt(key, sealed, AAD))
                .isInstanceOf(CryptoException.class);
    }

    @Test
    void wrongKeyCannotDecrypt() {
        byte[] sealed = EnvelopeCipher.encrypt(EnvelopeCipher.newKey(), bytes("Priya"), AAD);

        assertThatThrownBy(() -> EnvelopeCipher.decrypt(EnvelopeCipher.newKey(), sealed, AAD))
                .isInstanceOf(CryptoException.class);
    }

    private static byte[] bytes(String s) {
        return s.getBytes(StandardCharsets.UTF_8);
    }
}
