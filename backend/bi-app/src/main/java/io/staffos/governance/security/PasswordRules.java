package io.staffos.governance.security;

import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Locale;

/** What a new password must look like, and how temporary ones are made. */
public final class PasswordRules {
    static final int MIN_LENGTH = 8;

    /** BCrypt ignores everything after 72 bytes, so longer passwords would be silently cut. */
    static final int MAX_BYTES = 72;

    private static final SecureRandom RANDOM = new SecureRandom();

    /** Without characters that are easily mistaken for each other when read out or retyped. */
    private static final String ALPHABET = "ABCDEFGHJKMNPQRSTUVWXYZabcdefghjkmnpqrstuvwxyz23456789";

    private PasswordRules() {}

    static void check(String username, String password) {
        if (password.codePointCount(0, password.length()) < MIN_LENGTH) {
            throw invalid("新密码至少 " + MIN_LENGTH + " 位");
        }
        if (password.getBytes(StandardCharsets.UTF_8).length > MAX_BYTES) {
            throw invalid("新密码过长，最多 72 个字母或数字，或 24 个汉字");
        }
        if (password.toLowerCase(Locale.ROOT).equals(username.toLowerCase(Locale.ROOT))) {
            throw invalid("新密码不能与账号相同");
        }
    }

    private static BiException invalid(String message) {
        return new BiException(ErrorCode.INVALID_REQUEST, message);
    }

    /** A random password with about 92 bits of entropy. */
    public static String temporary() {
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < 16; i++) {
            out.append(ALPHABET.charAt(RANDOM.nextInt(ALPHABET.length())));
        }
        return out.toString();
    }
}
