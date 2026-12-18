package io.staffos.datasource.crypto;

import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Base64;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * Encrypts data source passwords at rest with AES-256-GCM. The key comes from the deployment (never
 * from the database), each value gets a fresh 12-byte nonce, and the stored form is {@code
 * v1:base64(nonce || ciphertext)} so the scheme can change later.
 */
public final class SecretCipher {
  private static final String PREFIX = "v1:";
  private static final int NONCE_BYTES = 12;
  private static final int TAG_BITS = 128;
  private static final int KEY_BYTES = 32;

  private final SecretKeySpec key;
  private final SecureRandom random = new SecureRandom();

  /**
   * @param base64Key a 32-byte key, Base64-encoded
   */
  public SecretCipher(String base64Key) {
    if (base64Key == null || base64Key.isBlank()) {
      throw new IllegalStateException(
          "bi.datasource.secret-key is required: a Base64-encoded 32-byte key");
    }
    byte[] raw = Base64.getDecoder().decode(base64Key.strip());
    if (raw.length != KEY_BYTES) {
      throw new IllegalStateException(
          "bi.datasource.secret-key must decode to 32 bytes, got " + raw.length);
    }
    this.key = new SecretKeySpec(raw, "AES");
  }

  public String encrypt(String plain) {
    byte[] nonce = new byte[NONCE_BYTES];
    random.nextBytes(nonce);
    try {
      Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
      c.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, nonce));
      byte[] ct = c.doFinal(plain.getBytes(StandardCharsets.UTF_8));
      ByteBuffer out = ByteBuffer.allocate(nonce.length + ct.length).put(nonce).put(ct);
      return PREFIX + Base64.getEncoder().encodeToString(out.array());
    } catch (GeneralSecurityException e) {
      throw new BiException(ErrorCode.INTERNAL, "Could not encrypt a credential", e);
    }
  }

  public String decrypt(String stored) {
    if (stored == null || !stored.startsWith(PREFIX)) {
      throw new BiException(ErrorCode.INTERNAL, "Unknown credential format");
    }
    byte[] all = Base64.getDecoder().decode(stored.substring(PREFIX.length()));
    if (all.length <= NONCE_BYTES) {
      throw new BiException(ErrorCode.INTERNAL, "Credential is truncated");
    }
    try {
      Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
      c.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, all, 0, NONCE_BYTES));
      byte[] plain = c.doFinal(all, NONCE_BYTES, all.length - NONCE_BYTES);
      return new String(plain, StandardCharsets.UTF_8);
    } catch (GeneralSecurityException e) {
      throw new BiException(
          ErrorCode.INTERNAL, "Could not decrypt a credential; was the secret key changed?", e);
    }
  }
}
