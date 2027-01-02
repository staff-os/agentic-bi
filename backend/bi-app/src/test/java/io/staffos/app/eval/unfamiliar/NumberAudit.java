package io.staffos.app.eval.unfamiliar;

import io.staffos.query.compile.OutputColumn;
import io.staffos.query.result.QueryResult;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.jspecify.annotations.Nullable;

/** 独立数字验收。由参考方预先给出列和绑定，绝不从被测计划推导期望。 */
final class NumberAudit {
    enum Verdict {
        VERIFIED,
        NO_REFERENCE,
        NO_RESULT,
        UNVERIFIED_BINDING,
        INCOMPLETE,
        WRONG_SOURCE,
        WRONG_CALIBER,
        WRONG_UNIT,
        WRONG_CONDITIONS,
        STALE_CONTEXT,
        WRONG_COLUMNS,
        WRONG_ROWS,
        WRONG_ORDER
    }

    enum Order {
        MULTISET,
        ORDERED
    }

    /** 行可包含空值。只有明确给出参考列、来源和口径，空结果才是可核对的断言。 */
    record Reference(
            List<String> columns,
            List<String> datasets,
            List<String> calibers,
            Order order,
            List<List<Object>> rows) {
        Reference {
            columns = required(columns);
            datasets = required(datasets);
            calibers = required(calibers);
            Objects.requireNonNull(order);
            int width = columns.size();
            if (rows.stream().anyMatch(r -> r.size() != width)) {
                throw new IllegalArgumentException("参考行与参考列不一致");
            }
            rows = rows.stream().map(row -> row.stream().toList()).toList();
        }

        private static List<String> required(List<String> keys) {
            if (keys.isEmpty()
                    || keys.stream().anyMatch(String::isBlank)
                    || new HashSet<>(keys).size() != keys.size()) {
                throw new IllegalArgumentException("参考键必须非空且唯一");
            }
            return List.copyOf(keys);
        }
    }

    private NumberAudit() {}

    /** 只读本轮完整结果。此判据尚不覆盖额外总计行，不能略过总计宣告通过。 */
    static Verdict check(
            @Nullable Reference expected,
            @Nullable QueryResult result,
            List<Map<String, Object>> fullRows) {
        if (expected == null) {
            return Verdict.NO_REFERENCE;
        }
        if (result == null || !"ok".equals(result.status())) {
            return Verdict.NO_RESULT;
        }
        var lineage = result.lineage();
        if (lineage.unverified() || lineage.datasets().isEmpty() || lineage.calibers().isEmpty()) {
            return Verdict.UNVERIFIED_BINDING;
        }
        if (result.truncated() || result.rowCount() != fullRows.size() || result.total() != null) {
            return Verdict.INCOMPLETE;
        }
        if (!BindingAudit.sameSources(expected.datasets(), lineage.datasets())) {
            return Verdict.WRONG_SOURCE;
        }
        if (!BindingAudit.sameSources(expected.calibers(), lineage.calibers())) {
            return Verdict.WRONG_CALIBER;
        }
        return compare(
                expected, result.columns().stream().map(OutputColumn::name).toList(), fullRows);
    }

    /** 除了无序行集，还可按参考查询的稳定排序逐行核对。金额不转为浮点，也不使用近似相等。 */
    static Verdict compare(
            Reference expected, List<String> columns, List<Map<String, Object>> fullRows) {
        if (!expected.columns().equals(columns)) {
            return Verdict.WRONG_COLUMNS;
        }
        try {
            if (!BindingAudit.sameRows(expected.rows(), columns, fullRows)) {
                return Verdict.WRONG_ROWS;
            }
        } catch (NumberFormatException nonFinite) {
            return Verdict.WRONG_ROWS;
        }
        if (expected.order() == Order.ORDERED) {
            for (int i = 0; i < fullRows.size(); i++) {
                var row = fullRows.get(i);
                var values = expected.rows().get(i);
                for (int j = 0; j < columns.size(); j++) {
                    if (!Objects.equals(
                            BindingAudit.normalize(values.get(j)),
                            BindingAudit.normalize(row.get(columns.get(j))))) {
                        return Verdict.WRONG_ORDER;
                    }
                }
            }
        }
        return Verdict.VERIFIED;
    }
}
