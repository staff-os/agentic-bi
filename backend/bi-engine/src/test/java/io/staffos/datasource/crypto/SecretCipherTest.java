package io.staffos.datasource.crypto;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Base64;
import java.util.Map;
import org.junit.jupiter.api.Test;

class SecretCipherTest {
    private static String key(byte fill) {
        byte[] raw = new byte[32];
        java.util.Arrays.fill(raw, fill);
        return Base64.getEncoder().encodeToString(raw);
    }

    @Test
    void supportsZeroDowntimeKeyRotationAndLegacyV1Decryption() {
        String oldKey = key((byte) 1);
        String newKey = key((byte) 2);

        SecretCipher legacy = new SecretCipher(oldKey);
        String v1Ciphertext = legacy.encrypt("db-pass-legacy");
        assertThat(v1Ciphertext).startsWith("v1:");

        SecretCipher rotated = new SecretCipher("k2", Map.of("k1", oldKey, "k2", newKey));
        String v2Ciphertext = rotated.encrypt("db-pass-new");
        assertThat(v2Ciphertext).startsWith("v2:k2:");
        assertThat(rotated.decrypt(v2Ciphertext)).isEqualTo("db-pass-new");
        assertThat(rotated.decrypt(v1Ciphertext)).isEqualTo("db-pass-legacy");
    }
}
