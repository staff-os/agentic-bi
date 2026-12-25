package io.staffos.datasource.crypto;

import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * Encrypts data source passwords at rest with AES-256-GCM. Supports single-key ({@code
 * v1:base64(...)}) and multi-key rotation ({@code v2:<keyId>:base64(...)}) formats so encryption
 * keys can be rotated without breaking existing stored credentials.
 */
public final class SecretCipher {
    private static final String V1_PREFIX = "v1:";
    private static final String V2_PREFIX = "v2:";
    private static final String DEFAULT_KEY_ID = "default";
    private static final int NONCE_BYTES = 12;
    private static final int TAG_BITS = 128;
    private static final int KEY_BYTES = 32;

    private final String activeKeyId;
    private final SecretKeySpec activeKey;
    private final Map<String, SecretKeySpec> keys;
    private final boolean keyRingMode;
    private final SecureRandom random = new SecureRandom();

    /**
     * @param base64Key a 32-byte key, Base64-encoded
     */
    public SecretCipher(String base64Key) {
        SecretKeySpec spec = decodeKey(base64Key);
        this.activeKeyId = DEFAULT_KEY_ID;
        this.activeKey = spec;
        this.keys = Map.of(DEFAULT_KEY_ID, spec);
        this.keyRingMode = false;
    }

    /**
     * Multi-key cipher for zero-downtime key rotation: encrypts with {@code activeKeyId} ({@code
     * v2:<kid>:...}) and decrypts both {@code v2:<kid>:...} and legacy {@code v1:...} values.
     */
    public SecretCipher(String activeKeyId, Map<String, String> base64Keys) {
        if (activeKeyId == null || activeKeyId.isBlank() || activeKeyId.contains(":")) {
            throw new IllegalStateException(
                    "Active key id must be non-blank and must not contain ':'");
        }
        if (base64Keys == null || !base64Keys.containsKey(activeKeyId)) {
            throw new IllegalStateException(
                    "Active key id '" + activeKeyId + "' not found in key ring");
        }
        Map<String, SecretKeySpec> decoded = new LinkedHashMap<>();
        base64Keys.forEach((id, raw) -> decoded.put(id, decodeKey(raw)));
        this.activeKeyId = activeKeyId;
        this.activeKey = decoded.get(activeKeyId);
        this.keys = Map.copyOf(decoded);
        this.keyRingMode = true;
    }

    private static SecretKeySpec decodeKey(String base64Key) {
        if (base64Key == null || base64Key.isBlank()) {
            throw new IllegalStateException(
                    "bi.datasource.secret-key is required: a Base64-encoded 32-byte key");
        }
        byte[] raw = Base64.getDecoder().decode(base64Key.strip());
        if (raw.length != KEY_BYTES) {
            throw new IllegalStateException(
                    "bi.datasource.secret-key must decode to 32 bytes, got " + raw.length);
        }
        return new SecretKeySpec(raw, "AES");
    }

    public String encrypt(String plain) {
        byte[] nonce = new byte[NONCE_BYTES];
        random.nextBytes(nonce);
        try {
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.ENCRYPT_MODE, activeKey, new GCMParameterSpec(TAG_BITS, nonce));
            byte[] ct = c.doFinal(plain.getBytes(StandardCharsets.UTF_8));
            ByteBuffer out = ByteBuffer.allocate(nonce.length + ct.length).put(nonce).put(ct);
            String encoded = Base64.getEncoder().encodeToString(out.array());
            return keyRingMode ? V2_PREFIX + activeKeyId + ":" + encoded : V1_PREFIX + encoded;
        } catch (GeneralSecurityException e) {
            throw new BiException(ErrorCode.INTERNAL, "Could not encrypt a credential", e);
        }
    }

    public String decrypt(String stored) {
        if (stored == null) {
            throw new BiException(ErrorCode.INTERNAL, "Unknown credential format");
        }
        if (stored.startsWith(V2_PREFIX)) {
            int sep = stored.indexOf(':', V2_PREFIX.length());
            if (sep <= V2_PREFIX.length()) {
                throw new BiException(ErrorCode.INTERNAL, "Unknown credential format");
            }
            String kid = stored.substring(V2_PREFIX.length(), sep);
            SecretKeySpec key = keys.get(kid);
            if (key == null) {
                throw new BiException(ErrorCode.INTERNAL, "Unknown credential key id: " + kid);
            }
            return decryptWith(key, stored.substring(sep + 1));
        }
        if (stored.startsWith(V1_PREFIX)) {
            String payload = stored.substring(V1_PREFIX.length());
            for (SecretKeySpec candidate : keys.values()) {
                try {
                    return decryptWith(candidate, payload);
                } catch (BiException ignored) {
                    // Try next key in ring for legacy v1 values.
                }
            }
            throw new BiException(
                    ErrorCode.INTERNAL,
                    "Could not decrypt a credential; was the secret key changed?");
        }
        throw new BiException(ErrorCode.INTERNAL, "Unknown credential format");
    }

    private static String decryptWith(SecretKeySpec key, String base64Payload) {
        byte[] all = Base64.getDecoder().decode(base64Payload);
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
                    ErrorCode.INTERNAL,
                    "Could not decrypt a credential; was the secret key changed?",
                    e);
        }
    }
}
