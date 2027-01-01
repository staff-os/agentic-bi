package io.staffos.app.eval.unfamiliar;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.staffos.app.eval.unfamiliar.ExperienceBaseline.Context;
import io.staffos.app.eval.unfamiliar.ExperienceBaseline.Observation;
import io.staffos.app.eval.unfamiliar.ExperienceBaseline.Sample;
import io.staffos.app.eval.unfamiliar.ExperienceBaseline.Split;
import io.staffos.app.eval.unfamiliar.ExperienceBaseline.Truth;
import io.staffos.app.eval.unfamiliar.NumberAudit.Order;
import io.staffos.app.eval.unfamiliar.NumberAudit.Reference;
import io.staffos.app.eval.unfamiliar.NumberAudit.Verdict;
import io.staffos.query.compile.OutputColumn;
import io.staffos.query.result.Lineage;
import io.staffos.query.result.QueryResult;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** 合成明细专门用于反例注入，真实查询和独立账本对照见 PaymentAuditTest。 */
class ExperienceBaselineTest {
    private static final Context FROZEN =
            new Context("revision", "model", "2026-12-01T00:00:00Z", "snapshot", "acl", 3);
    private static final List<String> KEYS = List.of("amount");
    private static final List<String> SECONDARY = List.of("amount", "shop");
    private static final Map<String, Object> A = row("A", 10);
    private static final Map<String, Object> B = row("B", 10);
    private static final Map<String, Object> C = row("C", new BigDecimal("10.001"));
    private static final List<Map<String, Object>> ROWS = List.of(A, A, B, C);

    private static Map<String, Object> row(String shop, Number amount) {
        return Map.of("shop", shop, "amount", amount);
    }

    private static Sample sample(List<String> keys, boolean desc) {
        List<List<Object>> rows =
                List.of(
                        List.of("A", 10),
                        List.of("A", 10),
                        List.of("B", 10),
                        List.of("C", new BigDecimal("10.001")));
        var reference =
                new Reference(
                        List.of("shop", "amount"),
                        List.of("payments"),
                        List.of("amount@v1"),
                        Order.ORDERED,
                        desc ? rows.reversed() : rows);
        var truth = new Truth(reference, "bound", "query", List.of("", "元"), keys);
        return new Sample("one", Split.ACCEPTANCE, "family", "root", "batch", truth);
    }

    private static QueryResult result(String source, String unit, boolean truncated) {
        var columns =
                List.of(
                        new OutputColumn("shop", "dimension", "shop", "门店", null, null, null, null),
                        new OutputColumn(
                                "amount",
                                "metric",
                                "amount",
                                "金额",
                                "amount@v1",
                                unit,
                                "currency",
                                null));
        var lineage =
                new Lineage(
                        "bound",
                        "query",
                        List.of("amount@v1"),
                        List.of(source),
                        null,
                        "snapshot",
                        "acl",
                        3,
                        false);
        return new QueryResult(
                "ok", columns, List.of(), null, 4, truncated, "result", lineage, List.of(), false,
                "", List.of(), null, null);
    }

    private static void verify(
            Sample sample, QueryResult result, List<Map<String, Object>> rows, Verdict verdict) {
        var baseline = new ExperienceBaseline(FROZEN, List.of(sample));
        var report = baseline.score(FROZEN, Map.of("one", new Observation(result, rows)));
        assertThat(report.counts()).isEqualTo(Map.of(verdict, 1));
    }

    @Test
    void keepsMultiplicityBindingsUnitsAndOffsettingErrors() {
        var declared = sample(KEYS, false);
        var normal = result("payments", "元", false);
        verify(declared, normal, ROWS, Verdict.VERIFIED);
        verify(declared, result("other", "元", false), ROWS, Verdict.WRONG_SOURCE);
        verify(declared, result("payments", "万元", false), ROWS, Verdict.WRONG_UNIT);
        verify(declared, result("payments", "元", true), ROWS, Verdict.INCOMPLETE);
        verify(declared, normal, List.of(A, B, C), Verdict.INCOMPLETE);
        verify(declared, normal, List.of(A, B, B, C), Verdict.WRONG_ROWS);
        verify(declared, normal, List.of(row("A", 9), A, row("B", 11), C), Verdict.WRONG_ROWS);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void allowsTiesOnlyWithinTheFullDeclaredKey(boolean desc) {
        var normal = result("payments", "元", false);
        // 10.001 与 10 显示相同，原值并不相等。
        var ties = desc ? List.of(C, A, B, A) : List.of(B, A, A, C);
        var crossed = desc ? List.of(B, C, A, A) : List.of(A, A, C, B);
        verify(sample(KEYS, desc), normal, ties, Verdict.VERIFIED);
        verify(sample(KEYS, desc), normal, crossed, Verdict.WRONG_ORDER);
        verify(sample(SECONDARY, desc), normal, ties, Verdict.WRONG_ORDER);
        verify(sample(SECONDARY, desc), normal, desc ? ROWS.reversed() : ROWS, Verdict.VERIFIED);
    }

    @Test
    void refusesLeakageEvenWhenTheWordingAndIdentifierChange() {
        var target = sample(KEYS, false);
        for (var overlap :
                List.of(
                        new Sample("two", Split.DEVELOPMENT, "family", "other", "new", null),
                        new Sample("two", Split.CALIBRATION, "copy", "root", "new", null),
                        new Sample("two", Split.DEVELOPMENT, "copy", "other", "batch", null),
                        new Sample("one", Split.ACCEPTANCE, "copy", "other", "new", null))) {
            assertThatThrownBy(() -> new ExperienceBaseline(FROZEN, List.of(target, overlap)))
                    .isInstanceOf(IllegalArgumentException.class);
        }
    }

    @Test
    void countsATaskOnlyWhenAllItsTurnsPass() {
        var first = sample(KEYS, false);
        var second = new Sample("two", Split.ACCEPTANCE, "family", "root", "batch", first.truth());
        var other =
                new Sample("three", Split.ACCEPTANCE, "family", "other", "batch", first.truth());
        var baseline = new ExperienceBaseline(FROZEN, List.of(first, second, other));
        var good = new Observation(result("payments", "元", false), ROWS);
        var bad = new Observation(result("payments", "万元", false), ROWS);
        var partial = baseline.score(FROZEN, Map.of("one", good, "two", bad, "three", good));
        assertThat(partial.counts()).isEqualTo(Map.of(Verdict.VERIFIED, 2, Verdict.WRONG_UNIT, 1));
        assertThat(partial.taskCount()).isEqualTo(2);
        assertThat(partial.verifiedTasks()).isOne();
        assertThat(baseline.score(FROZEN, Map.of("one", good)).verifiedTasks()).isZero();
        assertThat(
                        baseline.score(FROZEN, Map.of("one", good, "two", good, "three", good))
                                .verifiedTasks())
                .isEqualTo(2);
    }

    @Test
    void freezesExpectationsAndKeepsMissingEvidenceInTheDenominator() {
        var missing = new Sample("two", Split.ACCEPTANCE, "family", "root", "batch", null);
        var baseline = new ExperienceBaseline(FROZEN, List.of(sample(KEYS, false), missing));
        var changed = new ExperienceBaseline(FROZEN, List.of(sample(SECONDARY, false), missing));
        var reordered = new ExperienceBaseline(FROZEN, List.of(missing, sample(KEYS, false)));
        assertThat(baseline.digest()).isEqualTo(reordered.digest()).isNotEqualTo(changed.digest());
        var report = baseline.score(FROZEN, Map.of());
        assertThat(report.denominator()).isEqualTo(2);
        assertThat(report.counts())
                .isEqualTo(Map.of(Verdict.NO_REFERENCE, 1, Verdict.NO_RESULT, 1));
        var drift = new Context("revision", "model", "2026-12-01T00:00:00Z", "new", "acl", 3);
        assertThatThrownBy(() -> baseline.score(drift, Map.of()))
                .isInstanceOf(IllegalArgumentException.class);
        var observation = new Observation(result("payments", "元", false), ROWS);
        assertThat(baseline.score(FROZEN, Map.of("one", observation)).verifiedTasks()).isZero();
        assertThatThrownBy(() -> baseline.score(FROZEN, Map.of("other", observation)))
                .isInstanceOf(IllegalArgumentException.class);
        var stale = new ExperienceBaseline(drift, List.of(sample(KEYS, false)));
        assertThat(stale.score(drift, Map.of("one", observation)).counts())
                .isEqualTo(Map.of(Verdict.STALE_CONTEXT, 1));
    }
}
