package io.staffos.quality;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * What the latest check found. Holds counts only, never values of the data.
 *
 * @param checkedAt when it ran
 * @param day the day that was checked; null for the whole table
 * @param rows rows checked
 * @param findings one per check
 * @param failing ids of the checks that failed, kept over a check that could not be completed
 * @param error why it could not be completed; null when it was
 */
public record QualityResult(
        Instant checkedAt,
        @Nullable LocalDate day,
        long rows,
        List<Finding> findings,
        List<String> failing,
        @Nullable String error) {
    public QualityResult {
        findings = io.staffos.common.Copies.list(findings);
        failing = io.staffos.common.Copies.list(failing);
    }

    /** 报错时保留上次失败项只用于通知去重，不能据此断言本轮失败。 */
    public QualityResult after(@Nullable QualityResult previous) {
        return error == null || previous == null
                ? this
                : new QualityResult(checkedAt, day, rows, findings, previous.failing(), error);
    }

    /** 将本次每项检查汇总为运行状态。 */
    public Outcome outcome(QualityRule rule) {
        if (error != null) {
            return Outcome.UNKNOWN;
        }
        if (findings.stream().anyMatch(f -> f.outcome() == Outcome.FAIL)) {
            return Outcome.FAIL;
        }
        int expected =
                rule.nulls().size()
                        + (rule.keys().isEmpty() ? 0 : 1)
                        + (rule.rowChange() == null ? 0 : 1);
        return rows > 0
                        && expected > 0
                        && findings.size() == expected
                        && findings.stream().allMatch(f -> f.outcome() == Outcome.PASS)
                ? Outcome.PASS
                : Outcome.UNKNOWN;
    }

    /** How a check ended. */
    public enum Outcome {
        PASS,
        FAIL,
        /** There was not enough data to tell. */
        UNKNOWN
    }

    /**
     * One check.
     *
     * @param id stable id: null:field, keys or rows
     * @param name what was checked
     * @param detail what was found, in words
     */
    public record Finding(String id, String name, Outcome outcome, String detail) {}
}
