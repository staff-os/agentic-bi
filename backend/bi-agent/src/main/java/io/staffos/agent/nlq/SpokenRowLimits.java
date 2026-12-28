package io.staffos.agent.nlq;

import io.staffos.common.Scope;
import io.staffos.semantic.model.Dataset;
import io.staffos.semantic.model.Enums.AggFunction;
import io.staffos.semantic.model.Metric;
import io.staffos.semantic.model.SemanticModel;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/** 从单条记录限定中提取字段、比较符和单位，返回仍需解释的文本。 */
record SpokenRowLimits(Dataset ds, Scope scope, SemanticModel model, List<Metric> metrics) {
    private static final Pattern AND = Pattern.compile("并且|而且|同时|且|并");
    private static final Pattern COMPARE =
            Pattern.compile(
                    "^(.+?)(大于等于|小于等于|不低于|不少于|不高于|不超过|达到|至少|至多|超过|大于|高于|少于|低于|不到|小于|(?:正好|恰好)?等于|正好|恰好|为|是|=|在)?"
                        + "(-?[0-9]{1,12}(?:\\.[0-9]{1,6})?)([\\p{IsHan}a-zA-Z%]{1,10}?)(以上|以下)?$");

    /** 多条条件必须共同修饰同一个记录计数。整句核实完成后才写入查询。 */
    boolean conjunction(String text, Metric count, List<Extra.RowLimit> rows) {
        if (count.unit().isBlank() || text.contains("或")) {
            return false;
        }
        String noun = count.name().replaceFirst("(?:数量|数)$", "");
        var ending =
                Pattern.compile(
                                "^(.+?)的[，,]?(?:"
                                        + Pattern.quote(noun)
                                        + ")?(?:一共|总共|共)?有?(?:多少|几)"
                                        + Pattern.quote(count.unit())
                                        + "$")
                        .matcher(text);
        if (!ending.matches()) {
            return false;
        }
        String body = ending.group(1);
        String explicit =
                body.replaceFirst("^单(?:笔|条|次|份|个|" + Pattern.quote(count.unit()) + ")", "");
        String[] conditions = AND.split(explicit, -1);
        if ((conditions.length < 2 && body.equals(explicit))
                || conditions.length > 4
                || !recordKey(count)) {
            return false;
        }
        var combined = new ArrayList<Extra.RowLimit>();
        for (var term : conditions) {
            var part = limit(term.replaceFirst("的$", ""), noun);
            if (part == null
                    || combined.stream().anyMatch(prior -> prior.field().equals(part.field()))) {
                return false;
            }
            combined.add(part);
        }
        rows.addAll(combined);
        return true;
    }

    /** 只换算紧跟比较词的整数。中文倍数和物理单位同时出现时，仍须精确核对指标单位。 */
    private static String numeric(String term) {
        var match =
                Pattern.compile(
                                "^(.+?(?:至少|至多|达到|超过|大于|小于|低于|不超过|等于))([一二两三四五六七八九])([十百千万]?)([^一二两三四五六七八九十百千万零点]+)$")
                        .matcher(term);
        if (!match.matches()) {
            return term;
        }
        int factor =
                switch (match.group(3)) {
                    case "十" -> 10;
                    case "百" -> 100;
                    case "千" -> 1000;
                    case "万" -> 10000;
                    default -> 1;
                };
        return match.group(1) + TimePhrases.number(match.group(2)) * factor + match.group(4);
    }

    boolean recordKey(Metric count) {
        var caliber = model.caliber(count.defaultCaliber()).orElseThrow();
        var agg = caliber.aggregation();
        if (agg == null
                || agg.fn() != AggFunction.COUNT
                || !caliber.filters().isEmpty()
                || !Objects.equals(caliber.timeField(), ds.timeField())) {
            return false;
        }
        var id = ds.field(agg.field()).orElseThrow();
        if (id.sensitivity() > scope.clearance() || id.calculated()) {
            return false;
        }
        return switch (id.semanticType()) {
            case IDENTIFIER -> true;
            case TIME -> id.key().equals(ds.timeField()) && count.name().endsWith("记录数");
            case DIMENSION ->
                    id.sensitivity() == 0
                            && Objects.toString(id.description(), "")
                                    .split("：", 2)[0]
                                    .matches("(?i)(?:.+编号|.+单号|合同号|流水号|.*[批轮场班]号|.+[_-]id)");
            default -> false;
        };
    }

    boolean matchesObject(Metric count, String object, String unit) {
        if (object.equals("记录") && unit.equals("条")) {
            return true;
        }
        if (!unit.equals(count.unit())) {
            return false;
        }
        var agg =
                Objects.requireNonNull(
                        model.caliber(count.defaultCaliber()).orElseThrow().aggregation());
        var id = ds.field(agg.field()).orElseThrow();
        String noun = count.name().replaceFirst("(?:数量|数)$", "");
        if (!unit.isBlank() && noun.endsWith(unit)) {
            String action = noun.substring(0, noun.length() - unit.length());
            if (action.length() >= 2
                    && ds.name().contains(action)
                    && object.matches(Pattern.quote(action) + "(?:业务|记录|明细)")) {
                return true;
            }
        }
        return object.equals(noun)
                || object.equals("批次") && Objects.toString(id.description(), "").endsWith("批号");
    }

    Extra.@Nullable RowLimit limit(String term, String noun) {
        var matched = COMPARE.matcher(numeric(term));
        if (!matched.matches()) {
            return null;
        }
        String name = matched.group(1);
        String unit = matched.group(4);
        String op = Objects.toString(matched.group(2), "") + Objects.toString(matched.group(5), "");
        String fn =
                switch (op) {
                    case "为", "等于", "是", "=", "正好", "恰好", "正好等于", "恰好等于" -> "eq";
                    case "超过", "大于", "高于" -> "gt";
                    case "低于", "不到", "小于", "少于" -> "lt";
                    case "以上", "在以上", "达到", "至少", "大于等于", "不少于", "不低于" -> "gte";
                    case "以下", "在以下", "至多", "小于等于", "不超过", "不高于" -> "lte";
                    default -> "";
                };
        if (fn.isBlank()) {
            return null;
        }
        var candidates =
                metrics.stream()
                        .filter(m -> m.name().equals(name) || m.synonyms().contains(name))
                        .toList();
        if (candidates.isEmpty()) {
            var raw = SpokenField.resolve(name, unit, ds, model, scope, metrics);
            if (raw == null || raw.unit().isBlank()) {
                return null;
            }
            return new Extra.RowLimit(
                    raw.field().key(), name, noun, fn, new BigDecimal(matched.group(3)), unit);
        }
        if (candidates.size() != 1 || !unit.equals(SpokenMetrics.unit(candidates.getFirst()))) {
            return null;
        }
        var caliber = model.caliber(candidates.getFirst().defaultCaliber()).orElseThrow();
        var agg = caliber.aggregation();
        if (agg == null || agg.fn() != AggFunction.SUM || !caliber.filters().isEmpty()) {
            return null;
        }
        var f = ds.field(agg.field()).orElseThrow();
        if (f.sensitivity() > scope.clearance()
                || f.calculated()
                || f.semanticType() != io.staffos.semantic.model.Enums.SemanticType.MEASURE) {
            return null;
        }
        return new Extra.RowLimit(f.key(), name, noun, fn, new BigDecimal(matched.group(3)), unit);
    }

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
                                    + "(?:花了)?(超过|大于|低于|不到|小于|在)?([0-9]{1,10})(?:到([0-9]{1,10}))?((?!(?:以上|以下|之间)的)[\\p{IsHan}]{1,6}?)?(以上|以下|之间)?的");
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
                                .map(SpokenMetrics::unit)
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
