package io.staffos.app.intelligence;

import io.staffos.monitor.MonitorSpec.AlertSpec;
import io.staffos.query.protocol.FilterNode;
import io.staffos.query.protocol.SemanticQuery;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.jspecify.annotations.Nullable;

/** 比较告警实际取数语义。阈值与投递配置属于用户新选项，不能借此扩大回答范围。 */
final class AlertReuse {
    private AlertReuse() {}

    static List<String> unsupported(SemanticQuery q) {
        var reasons = new ArrayList<String>();
        if (q.metrics().stream().anyMatch(m -> m.projection() != null)) {
            reasons.add("PROJECTION_LOST");
        }
        if (q.needsFullCalculation()
                || q.metrics().size() != 1
                || !q.derived().isEmpty()
                || q.detailRows()
                || q.having() != null) {
            reasons.add("UNSUPPORTED_SOURCE");
        }
        if (q.metrics().stream().anyMatch(m -> m.caliber() != null)) {
            reasons.add("CALIBER_CHANGED");
        }
        if (q.limit() != null) {
            reasons.add("ORDER_LOST");
        }
        var t = q.time();
        if (t == null
                || t.allRecords()
                || t.days() != null
                || t.grain() != null
                || t.field() != null
                || t.calendar() != null
                || t.timezone() != null
                || t.compare().size() > 1) {
            reasons.add("PERIOD_CHANGED");
        }
        return reasons;
    }

    static List<String> differences(SemanticQuery q, AlertSpec a) {
        var reasons = unsupported(q);
        if (!reasons.isEmpty()) {
            return reasons;
        }
        if (!q.metrics().getFirst().metric().equals(a.metric())) {
            reasons.add("METRIC_CHANGED");
        }
        var time = Objects.requireNonNull(q.time());
        var range = time.range();
        if (range == null
                || !a.grain().relative().equals(range.relative())
                || !time.compare().stream()
                        .allMatch(c ->
                                a.conditions().items().stream()
                                        .anyMatch(cond -> c.equals(cond.compare())))) {
            reasons.add("PERIOD_CHANGED");
        }
        var dims = q.dimensions();
        if (dims.size() > 1
                || (!dims.isEmpty() && dims.getFirst().level() != null)
                || !Objects.equals(
                        dims.isEmpty() ? null : dims.getFirst().dimension(), a.splitBy())) {
            reasons.add("GROUP_CHANGED");
        }
        var where = new HashMap<String, List<String>>();
        if (!extract(q.filters(), where) || !where.equals(a.where())) {
            reasons.add("FILTER_CHANGED");
        }
        return reasons;
    }

    private static boolean extract(@Nullable FilterNode node, Map<String, List<String>> values) {
        if (node == null) {
            return true;
        }
        var children = node.and();
        if (children != null) {
            return children.stream().allMatch(n -> extract(n, values));
        }
        String field = node.field();
        if (field == null || values.containsKey(field)) {
            return false;
        }
        if ("eq".equals(node.op()) && node.value() instanceof String value) {
            values.put(field, List.of(value));
            return true;
        }
        if ("in".equals(node.op())
                && node.value() instanceof List<?> entries
                && !entries.isEmpty()
                && entries.stream().allMatch(String.class::isInstance)) {
            values.put(field, entries.stream().map(String.class::cast).toList());
            return true;
        }
        return false;
    }
}
