package io.staffos.monitor;

import io.staffos.common.BiException;
import io.staffos.monitor.MonitorSpec.AlertSpec;
import io.staffos.monitor.MonitorSpec.SubscriptionSpec;
import java.util.List;
import java.util.Set;

/** Checks of a spec that need nothing but the spec itself. */
final class MonitorRules {
    static final int MAX_NAME = 64;
    static final int MAX_RECIPIENTS = 50;
    static final int MAX_PER_OWNER = 20;
    static final int MAX_WHERE = 5;
    static final int MAX_CONDITIONS = 5;

    /** Values of the split dimension checked per run. */
    static final int MAX_SPLIT = 20;

    private static final Set<String> OPS = Set.of(">", ">=", "<", "<=");

    private MonitorRules() {}

    static String name(String name) {
        String n = name.strip();
        if (n.isEmpty()) {
            throw invalid("name", "名称不能为空");
        }
        if (n.length() > MAX_NAME) {
            throw invalid("name", "名称不能超过 " + MAX_NAME + " 个字");
        }
        return n;
    }

    static void validate(MonitorSpec spec) {
        if (spec.recipients().isEmpty()) {
            throw invalid("recipients", "至少需要一位收件人");
        }
        if (spec.recipients().size() > MAX_RECIPIENTS) {
            throw invalid("recipients", "收件人不能超过 " + MAX_RECIPIENTS + " 位");
        }
        if (spec.channels().isEmpty()) {
            throw invalid("channels", "至少选择一个渠道");
        }
        cadence(spec.cadence());
        if (spec instanceof AlertSpec a) {
            alert(a);
        } else if (spec instanceof SubscriptionSpec s && !s.filters().linkage().isEmpty()) {
            throw invalid("filters", "订阅不保存联动");
        }
    }

    static void cadence(Cadence c) {
        if (c.every() == Cadence.Every.WEEK && c.days().isEmpty()) {
            throw invalid("cadence.days", "每周推送至少选择一天");
        }
        if (c.every() == Cadence.Every.MONTH && (c.dayOfMonth() < 1 || c.dayOfMonth() > 28)) {
            throw invalid("cadence.day", "每月推送的日期只能是 1–28 日");
        }
    }

    private static void alert(AlertSpec a) {
        if (a.where().size() > MAX_WHERE) {
            throw invalid("where", "维度条件不能超过 " + MAX_WHERE + " 个");
        }
        a.where()
                .forEach((dim, values) -> {
                    if (values.isEmpty()) {
                        throw invalid("where." + dim, "维度条件至少选择一个值");
                    }
                });
        String split = a.splitBy();
        if (split != null && a.where().containsKey(split)) {
            throw invalid("splitBy", "拆分维度不能同时作为条件");
        }
        List<Condition> items = a.conditions().items();
        if (items.isEmpty()) {
            throw invalid("conditions", "至少需要一个告警条件");
        }
        if (items.size() > MAX_CONDITIONS) {
            throw invalid("conditions", "告警条件不能超过 " + MAX_CONDITIONS + " 个");
        }
        if (Set.copyOf(items).size() < items.size()) {
            throw invalid("conditions", "告警条件不能重复");
        }
        for (int i = 0; i < items.size(); i++) {
            condition(
                    a,
                    items.get(i),
                    a.conditions().single() ? "condition" : "conditions[" + i + "]");
        }
    }

    private static void condition(AlertSpec a, Condition c, String field) {
        if (c.kind() == Condition.Kind.ANOMALY) {
            return;
        }
        if (c.kind() == Condition.Kind.THRESHOLD) {
            Double v = c.value();
            if (c.op() == null || !OPS.contains(c.op())) {
                throw invalid(field + ".op", "比较方式只能是 >、>=、<、<=");
            }
            if (v == null || v.isNaN() || v.isInfinite()) {
                throw invalid(field + ".value", "阈值需要是数字");
            }
            return;
        }
        String cmp = c.compare();
        if (cmp == null || !a.grain().compares().contains(cmp)) {
            throw invalid(
                    field + ".compare",
                    a.grain().phrase()
                            + "只能用 "
                            + String.join(
                                    "、",
                                    a.grain().compares().stream()
                                            .sorted()
                                            .map(Condition::compareLabel)
                                            .toList())
                            + " 对比");
        }
        Double p = c.percent();
        if (p == null || !(p > 0) || p > 1000) {
            throw invalid(field + ".percent", "变化幅度需要在 0–1000% 之间");
        }
    }

    static BiException invalid(String field, String message) {
        return MonitorCodec.invalid(field, message);
    }
}
