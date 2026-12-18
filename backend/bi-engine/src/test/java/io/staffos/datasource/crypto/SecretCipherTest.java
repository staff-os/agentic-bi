package io.staffos.datasource.crypto;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.staffos.common.BiException;
import java.util.Base64;
import org.junit.jupiter.api.Test;

class SecretCipherTest {
  static final String KEY = Base64.getEncoder().encodeToString(new byte[32]);
  static final String OTHER =
      Base64.getEncoder().encodeToString("0123456789abcdef0123456789abcdef".getBytes());

  @Test
  void roundTripsWithAFreshNonceEachTime() {
    var c = new SecretCipher(KEY);
    String a = c.encrypt("s3cret-密码");
    String b = c.encrypt("s3cret-密码");
    assertThat(a).startsWith("v1:").isNotEqualTo(b).doesNotContain("s3cret");
    assertThat(c.decrypt(a)).isEqualTo("s3cret-密码");
    assertThat(c.decrypt(c.encrypt(""))).isEmpty();
  }

  @Test
  void anotherKeyCannotDecrypt() {
    String stored = new SecretCipher(KEY).encrypt("x");
    assertThatThrownBy(() -> new SecretCipher(OTHER).decrypt(stored))
        .isInstanceOf(BiException.class)
        .hasMessageContaining("secret key");
  }

  @Test
  void refusesBadKeysAndValues() {
    assertThatThrownBy(() -> new SecretCipher(" ")).isInstanceOf(IllegalStateException.class);
    assertThatThrownBy(() -> new SecretCipher(Base64.getEncoder().encodeToString(new byte[16])))
        .isInstanceOf(IllegalStateException.class);
    var c = new SecretCipher(KEY);
    assertThatThrownBy(() -> c.decrypt("plain")).isInstanceOf(BiException.class);
    assertThatThrownBy(() -> c.decrypt("v1:AAAA")).isInstanceOf(BiException.class);
  }
}
