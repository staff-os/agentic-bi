package io.staffos.reconcile;

import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.jspecify.annotations.Nullable;

/** 总计、分组分别核对。仅在完整匹配且独立总计可核实时给出一致结论。 */
public final class Reconciliation {
    public static final String TOTAL = "__TOTAL__";

    private Reconciliation() {}

    public enum RunState {
        QUEUED,
        RUNNING,
        MATCHED,
        MISMATCH,
        REVIEW_REQUIRED,
        FAILED,
        CANCELLED
    }

    public enum Partition {
        ALL,
        PARTITION
    }

    public record ReconcileDefinition(
            String metric,
            String controlDataset,
            String controlMetric,
            @Nullable String groupKey,
            @Nullable String controlKey,
            YearMonth period,
            String unit,
            Integer scale,
            RoundingMode rounding,
            Partition scopeRef,
            String batch) {
        public boolean grouped() {
            return groupKey != null;
        }

        public void validate() {
            if (!key(metric)
                    || !key(controlDataset)
                    || !key(controlMetric)
                    || metric.equals(controlMetric)
                    || grouped() != (controlKey != null)
                    || grouped() && (!key(groupKey) || !key(controlKey))
                    || period == null
                    || period.getYear() < 1900
                    || period.getYear() > 9998
                    || unit == null
                    || unit.isBlank()
                    || unit.length() > 24
                    || !validPrecision()
                    || scopeRef == null
                    || batch == null
                    || !batch.matches("[a-zA-Z0-9_.-]{1,80}")) {
                throw new BiException(ErrorCode.INVALID_REQUEST, "请核对指标、分组、月份、批次、单位和金额精度");
            }
        }

        private boolean validPrecision() {
            return scale != null
                    && scale >= 0
                    && scale <= 8
                    && rounding != null
                    && rounding != RoundingMode.UNNECESSARY;
        }

        private static boolean key(@Nullable String key) {
            return key != null && key.matches("[a-zA-Z_][a-zA-Z0-9_]{0,127}");
        }

        BigDecimal amount(BigDecimal n) {
            return n.setScale(scale, rounding);
        }
    }

    public record Entry(String code, @Nullable BigDecimal amount) {}

    public record ReconcileDifference(
            String code,
            @Nullable String actual,
            @Nullable String expected,
            @Nullable String delta,
            String reason) {}

    public record ReconcileCounts(
            int matched,
            int different,
            int missingActual,
            int missingControl,
            int unknown,
            boolean totalMatches,
            boolean complete) {}

    public record Comparison(
            RunState state, ReconcileCounts counts, List<ReconcileDifference> details) {
        public Comparison {
            details = List.copyOf(details);
        }
    }

    /** 无法等价核对时不能给出相符结论。 */
    public static final class Incomplete extends RuntimeException {
        private static final long serialVersionUID = 1L;

        public Incomplete(String code) {
            super(code);
        }
    }

    public static Comparison compare(
            ReconcileDefinition definition, List<Entry> actual, List<Entry> control) {
        definition.validate();
        var a = index(actual);
        var b = index(control);
        if (!a.containsKey(TOTAL) || !b.containsKey(TOTAL)) {
            throw new Incomplete("MISSING_TOTAL");
        }
        var rows = new ArrayList<ReconcileDifference>();
        var all = new LinkedHashSet<>(a.keySet());
        all.addAll(b.keySet());
        all.remove(TOTAL);
        if (!definition.grouped() && !all.isEmpty()) {
            throw new Incomplete("UNEXPECTED_GROUP");
        }
        int matched = 0;
        int different = 0;
        int missingActual = 0;
        int missingControl = 0;
        int unknown = 0;
        for (String key : all) {
            var diff = diff(definition, key, a, b);
            switch (diff.reason()) {
                case "MATCHED" -> matched++;
                case "MISSING_CONTROL" -> missingControl++;
                case "MISSING_ACTUAL" -> missingActual++;
                case "DIFFERENT" -> different++;
                default -> unknown++;
            }
            rows.add(diff);
        }
        var total = diff(definition, TOTAL, a, b);
        boolean totalMatches = "MATCHED".equals(total.reason());
        if ("UNKNOWN".equals(total.reason())) {
            unknown++;
        }
        boolean balance =
                !definition.grouped() || (balances(definition, a) && balances(definition, b));
        boolean complete = unknown == 0 && balance;
        boolean equal = totalMatches && different + missingActual + missingControl == 0;
        rows.addFirst(total);
        return new Comparison(
                !complete ? RunState.REVIEW_REQUIRED : equal ? RunState.MATCHED : RunState.MISMATCH,
                new ReconcileCounts(
                        matched,
                        different,
                        missingActual,
                        missingControl,
                        unknown,
                        totalMatches,
                        complete),
                rows);
    }

    private static Map<String, BigDecimal> index(List<Entry> entries) {
        Map<String, BigDecimal> index = new LinkedHashMap<>();
        for (Entry e : entries) {
            if (e.code() == null || e.code().isBlank() || !e.code().strip().equals(e.code())) {
                throw new Incomplete("INVALID_KEY");
            }
            if (index.containsKey(e.code())) {
                throw new Incomplete("DUPLICATE_KEY");
            }
            index.put(e.code(), e.amount());
        }
        return index;
    }

    private static boolean balances(ReconcileDefinition d, Map<String, BigDecimal> amounts) {
        if (amounts.size() < 2 || amounts.get(TOTAL) == null) {
            return false;
        }
        var sum =
                amounts.entrySet().stream()
                        .filter(e -> !TOTAL.equals(e.getKey()))
                        .map(Map.Entry::getValue)
                        .filter(Objects::nonNull)
                        .map(d::amount)
                        .reduce(BigDecimal.ZERO, BigDecimal::add);
        return sum.compareTo(d.amount(amounts.get(TOTAL))) == 0;
    }

    private static ReconcileDifference diff(
            ReconcileDefinition d,
            String key,
            Map<String, BigDecimal> a,
            Map<String, BigDecimal> b) {
        BigDecimal x = a.get(key) == null ? null : d.amount(a.get(key));
        BigDecimal y = b.get(key) == null ? null : d.amount(b.get(key));
        String reason;
        if (a.containsKey(key) && x == null || b.containsKey(key) && y == null) {
            reason = "UNKNOWN";
        } else if (x == null) {
            reason = "MISSING_ACTUAL";
        } else if (y == null) {
            reason = "MISSING_CONTROL";
        } else {
            reason = x.compareTo(y) == 0 ? "MATCHED" : "DIFFERENT";
        }
        return new ReconcileDifference(
                key,
                x == null ? null : x.toPlainString(),
                y == null ? null : y.toPlainString(),
                x == null || y == null ? null : x.subtract(y).toPlainString(),
                reason);
    }
}
