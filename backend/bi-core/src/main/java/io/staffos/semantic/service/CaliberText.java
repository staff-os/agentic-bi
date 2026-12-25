package io.staffos.semantic.service;

import io.staffos.semantic.model.Aggregation;
import io.staffos.semantic.model.Dataset;
import io.staffos.semantic.model.Dataset.DatasetField;
import io.staffos.semantic.model.Enums.Additivity;
import io.staffos.semantic.model.Enums.AggFunction;
import io.staffos.semantic.model.FieldFilter;
import io.staffos.semantic.model.MetricCaliber;
import io.staffos.semantic.model.SemanticModel;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;

/** Plain-language descriptions of calibers and of what changed between two versions. */
public final class CaliberText {
    private static final Map<String, String> OPS =
            Map.ofEntries(
                    Map.entry("eq", "等于"),
                    Map.entry("ne", "不等于"),
                    Map.entry("in", "属于"),
                    Map.entry("not_in", "不属于"),
                    Map.entry("gt", "大于"),
                    Map.entry("gte", "大于等于"),
                    Map.entry("lt", "小于"),
                    Map.entry("lte", "小于等于"),
                    Map.entry("between", "介于"),
                    Map.entry("like", "包含"),
                    Map.entry("is_null", "为空"));
    private static final Pattern KEY = Pattern.compile("[a-z][a-z0-9_]*");

    private CaliberText() {}

    /** 对「交易订单」的 pay_amount 求和，只统计 订单状态 属于 已支付；按 支付日期 归入时间；可加。 */
    public static String describe(MetricCaliber c, SemanticModel model) {
        String expression = c.expression();
        if (expression != null) {
            return "由 " + expression(expression, model) + " 计算；合计与对比按各指标的合计重新计算";
        }
        Dataset ds = model.dataset(c.dataset()).orElse(null);
        String on = ds == null ? c.dataset() : ds.name();
        StringBuilder out = new StringBuilder("对「").append(on).append("」");
        Aggregation single = c.aggregation();
        if (c.isRatio()) {
            out.append("计算 ")
                    .append(agg(Objects.requireNonNull(c.numerator()), ds))
                    .append(" ÷ ")
                    .append(agg(Objects.requireNonNull(c.denominator()), ds));
        } else if (single != null) {
            out.append("的 ").append(agg(single, ds));
        }
        if (!c.filters().isEmpty()) {
            out.append("，只统计 ")
                    .append(
                            c.filters().stream()
                                    .map(f -> filter(f, ds))
                                    .collect(Collectors.joining("、")));
        }
        out.append("；按 ").append(field(c.timeField(), ds)).append(" 归入时间；");
        out.append(additivity(c.additivity()));
        return out.toString();
    }

    /** What changed from {@code before} to {@code after}, one line per aspect. */
    public static List<String> diff(
            @Nullable MetricCaliber before, MetricCaliber after, SemanticModel model) {
        List<String> out = new ArrayList<>();
        if (before == null) {
            out.add("首个版本");
            return out;
        }
        Dataset ds = model.dataset(after.dataset()).orElse(null);
        if (!Objects.equals(before.expression(), after.expression())) {
            out.add(
                    "表达式："
                            + expression(String.valueOf(before.expression()), model)
                            + " → "
                            + expression(String.valueOf(after.expression()), model));
        }
        if (!Objects.equals(before.aggregation(), after.aggregation())
                || !Objects.equals(before.numerator(), after.numerator())
                || !Objects.equals(before.denominator(), after.denominator())) {
            out.add("计算：" + measure(before, ds) + " → " + measure(after, ds));
        }
        for (FieldFilter f : after.filters()) {
            if (!before.filters().contains(f)) {
                out.add("过滤条件：新增「" + filter(f, ds) + "」");
            }
        }
        for (FieldFilter f : before.filters()) {
            if (!after.filters().contains(f)) {
                out.add("过滤条件：去掉「" + filter(f, ds) + "」");
            }
        }
        if (!before.timeField().equals(after.timeField())) {
            out.add("时间字段：" + field(before.timeField(), ds) + " → " + field(after.timeField(), ds));
        }
        if (before.additivity() != after.additivity()) {
            out.add(
                    "可加性："
                            + additivity(before.additivity())
                            + " → "
                            + additivity(after.additivity()));
        }
        LocalDate from = after.effectiveFrom();
        if (out.isEmpty() && from != null && !from.equals(before.effectiveFrom())) {
            LocalDate old = before.effectiveFrom();
            out.add("计算方式不变，口径生效日期：" + (old == null ? "未记录" : old) + " → " + from);
        }
        if (out.isEmpty()) {
            out.add("没有变化");
        }
        return out;
    }

    /** A field's display name: its dimension's name, a short description, or its key. */
    public static String field(String key, @Nullable Dataset ds) {
        if (ds == null) {
            return key;
        }
        DatasetField f = ds.field(key).orElse(null);
        if (f == null) {
            return key;
        }
        String d = f.description();
        if (d != null && !d.isBlank() && d.length() <= 20) {
            return d;
        }
        return key;
    }

    private static String measure(MetricCaliber c, @Nullable Dataset ds) {
        if (c.isRatio()) {
            return agg(Objects.requireNonNull(c.numerator()), ds)
                    + " ÷ "
                    + agg(Objects.requireNonNull(c.denominator()), ds);
        }
        Aggregation a = c.aggregation();
        return a == null ? "—" : agg(a, ds);
    }

    /** 比率中一项的显示名称。求和直接用字段名称，其他聚合写明算法。 */
    public static String part(Aggregation a, @Nullable Dataset ds) {
        return a.fn() == AggFunction.SUM ? field(a.field(), ds) : agg(a, ds);
    }

    private static String agg(Aggregation a, @Nullable Dataset ds) {
        String f = field(a.field(), ds);
        return switch (a.fn()) {
            case SUM -> f + " 求和";
            case COUNT -> f + " 计数";
            case COUNT_DISTINCT -> f + " 去重计数";
            case AVG -> f + " 平均值";
            case MIN -> f + " 最小值";
            case MAX -> f + " 最大值";
        };
    }

    private static String filter(FieldFilter f, @Nullable Dataset ds) {
        String op = OPS.getOrDefault(f.op(), f.op());
        String values = f.values().stream().map(String::valueOf).collect(Collectors.joining(", "));
        return field(f.field(), ds) + " " + op + (values.isEmpty() ? "" : " " + values);
    }

    private static String additivity(Additivity a) {
        return switch (a) {
            case ADDITIVE -> "可加";
            case SEMI_ADDITIVE -> "半可加（沿时间取期末值）";
            case NON_ADDITIVE -> "不可加（合计按口径重新计算）";
        };
    }

    /** Writes metric keys in an expression as their names: {@code gmv / order_cnt} → GMV ÷ 订单数. */
    private static String expression(String expr, SemanticModel model) {
        Matcher m = KEY.matcher(expr);
        StringBuilder out = new StringBuilder();
        while (m.find()) {
            String name = model.metric(m.group()).map(x -> x.name()).orElse(m.group());
            m.appendReplacement(out, Matcher.quoteReplacement(name));
        }
        m.appendTail(out);
        return out.toString().replace("/", "÷").replace("*", "×");
    }
}
