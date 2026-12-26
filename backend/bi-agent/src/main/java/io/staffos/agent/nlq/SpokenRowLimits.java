package io.staffos.agent.nlq;

import io.staffos.common.Scope;
import io.staffos.semantic.model.Dataset;
import io.staffos.semantic.model.Metric;
import io.staffos.semantic.model.SemanticModel;
import java.math.BigDecimal;
import java.util.List;
import java.util.Objects;
import java.util.regex.Pattern;

/** 从单条记录限定中提取字段、比较符和单位，返回仍需解释的文本。 */
record SpokenRowLimits(Dataset ds, Scope scope, SemanticModel model, List<Metric> metrics) {
    private static String fieldUnit(String label) {
        if (label.endsWith("秒数")) {
            return "秒";
        }
        if (label.endsWith("分钟")) {
            return "分钟";
        }
        if (label.endsWith("天数")) {
            return "天";
        }
        return label.endsWith("评分") ? "分" : "";
    }

    String consume(String rest, List<Extra.RowLimit> rows) {
        for (var f : ds.fields()) {
            if (f.semanticType() != io.staffos.semantic.model.Enums.SemanticType.MEASURE
                    || f.sensitivity() > scope.clearance()) {
                continue;
            }
            String label = f.description();
            if (label == null || label.length() < 2) {
                continue;
            }
            String unit = fieldUnit(label);
            String stem = label.replaceFirst("(?:秒数|分钟|天数|评分)$", "");
            if (stem.length() < 2) {
                continue;
            }
            var pattern =
                    Pattern.compile(
                            Pattern.quote(stem)
                                    + "(?:花了)?(超过|大于|低于|不到|小于|在)?([0-9]{1,10})(?:到([0-9]{1,10}))?(分钟|秒|天|分|元|公斤)?(以上|以下|之间)?的");
            var m = pattern.matcher(rest);
            if (!m.find()) {
                continue;
            }
            String u = m.group(4);
            if (unit.isEmpty()) {
                var bound =
                        metrics.stream()
                                .filter(metric -> {
                                    var a =
                                            model.caliber(metric.defaultCaliber())
                                                    .orElseThrow()
                                                    .aggregation();
                                    return a != null && a.field().equals(f.key());
                                })
                                .map(Metric::unit)
                                .distinct()
                                .toList();
                if (bound.size() != 1) {
                    continue;
                }
                unit = bound.getFirst();
            }
            if (u != null && !u.equals(unit)) {
                continue;
            }
            String op = Objects.toString(m.group(1), "") + Objects.toString(m.group(5), "");
            var n = new BigDecimal(m.group(2));
            String fn =
                    switch (op) {
                        case "超过", "大于" -> "gt";
                        case "低于", "小于", "不到" -> "lt";
                        case "以上" -> "gte";
                        case "以下" -> "lte";
                        default -> "";
                    };
            if ("在之间".equals(op) && m.group(3) != null) {
                var high = new BigDecimal(m.group(3));
                if (high.compareTo(n) < 0) {
                    continue;
                }
                rows.add(new Extra.RowLimit(f.key(), label, "记录", "gte", n, unit));
                rows.add(new Extra.RowLimit(f.key(), label, "记录", "lte", high, unit));
            } else if (!fn.isEmpty() && m.group(3) == null) {
                rows.add(new Extra.RowLimit(f.key(), label, "记录", fn, n, unit));
            } else {
                continue;
            }
            return m.replaceFirst("");
        }
        return rest;
    }
}
