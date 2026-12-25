package io.staffos.datasource;

import java.time.Instant;
import org.jspecify.annotations.Nullable;

/**
 * Outcome of a connection test.
 *
 * @param ok the connection opened and answered
 * @param kind failure class; empty on success
 * @param title short message for the user
 * @param hint what to do next
 * @param detail the driver's message, trimmed, for experts
 * @param product database product, e.g. {@code MySQL}
 * @param version database version
 * @param latencyMs time to open and check the connection
 * @param testedAt when
 */
public record TestResult(
        boolean ok,
        @Nullable ErrorKind kind,
        String title,
        String hint,
        String detail,
        String product,
        String version,
        long latencyMs,
        Instant testedAt) {

    static final int MAX_DETAIL = 500;

    public static TestResult success(
            String product, String version, long latencyMs, Instant testedAt) {
        return new TestResult(
                true,
                null,
                "连接成功",
                "平台始终以只读方式使用该连接；仍建议使用只读账号。",
                "",
                product,
                version,
                latencyMs,
                testedAt);
    }

    public static TestResult failure(
            ErrorKind kind, String detail, long latencyMs, Instant testedAt) {
        String d = detail == null ? "" : detail.strip();
        if (d.length() > MAX_DETAIL) {
            d = d.substring(0, MAX_DETAIL) + "…";
        }
        return new TestResult(
                false, kind, kind.label(), kind.hint(), d, "", "", latencyMs, testedAt);
    }
}
