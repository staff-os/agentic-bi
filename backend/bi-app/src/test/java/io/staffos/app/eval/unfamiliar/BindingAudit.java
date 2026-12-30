package io.staffos.app.eval.unfamiliar;

import io.staffos.common.Hashing;
import java.math.BigDecimal;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;

/** 独立复核不改冻结评分。只写实际绑定摘要和固定判定，不保留问题、取值或业务行。 */
record BindingAudit(String event, String datasets, String calibers, String check) {
    static BindingAudit check(
            BusinessCase.Reply reply, @Nullable BlindQuestion expected, List<List<Object>> gold) {
        if (!reply.answered() || reply.result() == null) {
            String status =
                    expected == null
                            ? "NO_REFERENCE"
                            : expected.clarifiable() && "clarification".equals(reply.type())
                                    ? "REVIEW_CLARIFICATION"
                                    : "NO_RESULT";
            return new BindingAudit(reply.type(), "-", "-", status);
        }
        var result = reply.result();
        var lineage = result.lineage();
        String status;
        if (expected == null) {
            status = "NO_REFERENCE";
        } else if (expected.sql().isEmpty()) {
            status = "UNEXPECTED_ANSWER";
        } else if (lineage.unverified() || lineage.datasets().isEmpty()) {
            status = "UNVERIFIED";
        } else if (result.truncated()) {
            status = "REVIEW_LIMIT";
        } else if (expected.rule() != BlindQuestion.Rule.ROWS) {
            status = "PARTIAL_" + expected.rule();
        } else {
            var columns = result.columns().stream().map(c -> c.name()).toList();
            status = sameRows(gold, columns, reply.rows()) ? "ROWS_EQUAL" : "REVIEW_ROWS";
        }
        return new BindingAudit(
                reply.type(), digest(lineage.datasets()), digest(lineage.calibers()), status);
    }

    private static String digest(List<String> keys) {
        return keys.isEmpty() ? "-" : Hashing.sha256(keys.stream().sorted().toList().toString());
    }

    static boolean sameSources(List<String> expected, List<String> actual) {
        return !actual.isEmpty() && new HashSet<>(expected).equals(new HashSet<>(actual));
    }

    /** 按约定列序比较多重集合。缺列与空值、重复与去重、空集与零分别处理。 */
    static boolean sameRows(
            List<List<Object>> gold, List<String> columns, List<Map<String, Object>> rows) {
        if (columns.isEmpty()
                || columns.size() != new HashSet<>(columns).size()
                || gold.size() != rows.size()
                || gold.stream().anyMatch(r -> r.size() != columns.size())
                || rows.stream()
                        .anyMatch(r ->
                                r.size() != columns.size() || !r.keySet().containsAll(columns))) {
            return false;
        }
        return counts(gold)
                .equals(
                        counts(
                                rows.stream()
                                        .map(r -> columns.stream().map(r::get).toList())
                                        .toList()));
    }

    private static Map<List<Object>, Long> counts(List<List<Object>> rows) {
        return rows.stream()
                .map(row -> row.stream().map(BindingAudit::normalize).toList())
                .collect(Collectors.groupingBy(Function.identity(), Collectors.counting()));
    }

    private static @Nullable Object normalize(@Nullable Object v) {
        if (v instanceof Number n) {
            return new BigDecimal(n.toString()).stripTrailingZeros();
        }
        return v instanceof java.sql.Date d ? d.toLocalDate().toString() : v;
    }

    String summary() {
        return String.join("\t", event, datasets, calibers, check);
    }
}
