package io.staffos.agent.nlq;

import io.staffos.query.protocol.SemanticQuery;
import io.staffos.query.protocol.SemanticQuery.MetricRef;
import io.staffos.semantic.model.Metric;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/** 对明确的合计运算独立核对操作数、时间与量纲。 */
record SpokenArithmetic(SpokenCalculations source) {
    private static final Pattern REFERENCED =
            Pattern.compile(
                    "^(?:(?:过程中|期间)?(?:减少|相差|减少了|减轻|差)了?多少(.{1,6}?)[？?，,])?(?:比较|对比|计算)?的?总(.{2,24}?)[和与、]总(.{2,24}?)[，,](前者|后者)(?:减去?|扣减)(前者|后者)$");
    private static final Pattern DIFFERENCE =
            Pattern.compile("^(?:根据|用|按)?(.{2,24}?)(?:减去|扣减)(.{2,24}?)(?:计算|求|算)(?:两者的?)?差额$");
    private static final Pattern TOTALS =
            Pattern.compile(
                    "^总(.{2,24}?)(?:减去?|扣减|减掉)总(.{2,24}?)(?:[，,](?:差|相差|剩|还剩|结果是)(?:多少|几)(.{1,8}))?$");
    private static final Pattern DEFINITION =
            Pattern.compile(
                    "^(总额|总和|总收入|总支出|总成本|总费用|总开销|总金额|总数|总数量)(?:定义为|等于|是|按)(.{2,24}?)(加上|减去)(.{2,24}?)[，,](?:计算|算|求|帮我算)(?:一下|结果|总数)?$");
    private static final Pattern NET =
            Pattern.compile(
                    "^(?:(退|扣)完钱后)?(净[一-龥]{1,4})(?:了|是)?(?:多少|多少钱)[？?，,]\\2(?:按|等于|用)(.{2,24}?)(?:扣减|减去)(.{2,24})$");

    /** 先校验指代和显式算式，再用已绑定的标识生成计算。 */
    ParseOutcome.@Nullable Understood declared(String text, Dates dates) {
        String body =
                text.replaceFirst("^" + Pattern.quote(source.ds().name()) + "[，,的]?", "")
                        .replaceFirst("[。]$", "");
        if (TOTALS.matcher(body).matches() || DEFINITION.matcher(body).matches()) {
            return expression(body, dates);
        }
        var order = REFERENCED.matcher(body);
        if (order.matches()) {
            var first = total(order.group(2));
            var second = total(order.group(3));
            if (first == null
                    || second == null
                    || order.group(4).equals(order.group(5))
                    || order.group(1) != null
                            && !order.group(1).equals(SpokenMetrics.unit(first))) {
                return null;
            }
            return order.group(4).equals("前者")
                    ? difference(first, second, dates)
                    : difference(second, first, dates);
        }
        var net = NET.matcher(body);
        if (net.matches()) {
            var left = source.measure(net.group(3));
            var right = source.measure(net.group(4));
            if (left == null
                    || right == null
                    || !"元".equals(SpokenMetrics.unit(left))
                    || net.group(1) != null && !right.name().startsWith(net.group(1))
                    || source.metrics().stream()
                            .anyMatch(m ->
                                    m.name().equals(net.group(2))
                                            || m.synonyms().contains(net.group(2)))) {
                return null;
            }
            return difference(left, right, dates);
        }
        var diff = DIFFERENCE.matcher(body);
        return diff.matches()
                ? difference(source.measure(diff.group(1)), source.measure(diff.group(2)), dates)
                : null;
    }

    private ParseOutcome.@Nullable Understood expression(String body, Dates dates) {
        var totals = TOTALS.matcher(body);
        if (totals.matches()) {
            var first = total(totals.group(1));
            var second = total(totals.group(2));
            return first != null
                            && (totals.group(3) == null
                                    || totals.group(3).equals(SpokenMetrics.unit(first)))
                    ? difference(first, second, dates)
                    : null;
        }
        var defined = DEFINITION.matcher(body);
        if (defined.matches()) {
            var left = source.measure(defined.group(2));
            var right = source.measure(defined.group(4));
            String name = defined.group(1);
            if (left == null
                    || right == null
                    || left.unit().isBlank()
                    || !source.plainSum(left)
                    || !source.plainSum(right)
                    || name.matches("总(?:额|收入|支出|成本|费用|开销|金额)")
                            && !SpokenMetrics.unit(left).matches("元|美元|欧元|港元|日元")
                    || source.metrics().stream()
                            .anyMatch(m -> m.name().equals(name) || m.synonyms().contains(name))) {
                return null;
            }
            return read(defined.group(2) + defined.group(3) + defined.group(4), dates, List.of());
        }
        return null;
    }

    private @Nullable Metric total(String term) {
        var metric = source.measure(term);
        if (source.metrics().stream()
                .anyMatch(m ->
                        (m.name().equals("总" + term) || m.synonyms().contains("总" + term))
                                && !m.equals(metric))) {
            return null;
        }
        return metric;
    }

    private ParseOutcome.@Nullable Understood difference(
            @Nullable Metric left, @Nullable Metric right, Dates dates) {
        if (left == null
                || right == null
                || left.equals(right)
                || left.unit().isBlank()
                || !left.unit().equals(right.unit())
                || !source.summable(left)
                || !source.summable(right)
                || !source.plainSum(left)
                || !source.plainSum(right)) {
            return null;
        }
        var a = source.model().caliber(left.defaultCaliber()).orElseThrow();
        var b = source.model().caliber(right.defaultCaliber()).orElseThrow();
        if (!java.util.Objects.equals(a.timeField(), b.timeField())) {
            return null;
        }
        return answer(
                dates,
                List.of(),
                left,
                right,
                left.key() + " - " + right.key(),
                left.name() + " - " + right.name());
    }

    /** 只接受已绑定的原子合计。乘法必须明确两侧都先求和，不能代替逐行乘积。 */
    ParseOutcome.@Nullable Understood read(String body, Dates dates, List<String> groups) {
        body = normalize(body);
        // 复述的名称须一致，除数必须是本次差额的一个操作数。
        var relative =
                Pattern.compile(
                                "^(?:([一-龥]{1,8}率)(?:是多少)?[？?，,]\\1(?:等于|=))?(.{2,24}?)减去(.{2,24}?)[，,]再除以(.{2,24}?)[。]?$")
                        .matcher(body);
        boolean scaled = relative.matches();
        if (scaled) {
            if (relative.group(1) != null
                    && (relative.group(1).matches(".*(?:按|各|每|的|仅|只|不|排除|且|或).*")
                            || source.metrics().stream()
                                    .anyMatch(m ->
                                            m.name().equals(relative.group(1))
                                                    || m.synonyms().contains(relative.group(1))))) {
                return null;
            }
            body = relative.group(2) + "减去" + relative.group(3);
        }
        var parts = Pattern.compile("^(.+?)(加上|减去|乘以)(.+?)(?:之?后(?:的结果)?|的结果)?$").matcher(body);
        if (!parts.matches()) {
            return null;
        }
        String op =
                switch (parts.group(2)) {
                    case "加上" -> "+";
                    case "减去" -> "-";
                    default -> "*";
                };
        var left = source.measure(parts.group(1).replaceFirst("合计$", ""));
        var right = source.measure(parts.group(3).replaceFirst("合计$", ""));
        if (left == null
                || right == null
                || left.equals(right)
                || !source.summable(left)
                || !source.summable(right)) {
            return null;
        }
        if (!compatible(parts, op, left, right)) {
            return null;
        }
        String expr = left.key() + " " + op + " " + right.key();
        String label = left.name() + " " + op + " " + right.name();
        if (scaled) {
            var divisor = source.measure(relative.group(4));
            if (divisor == null
                    || !divisor.equals(left) && !divisor.equals(right)
                    || !source.plainSum(left)
                    || !source.plainSum(right)) {
                return null;
            }
            expr = "(" + expr + ") * 1.0 / " + divisor.key();
            label = "(" + label + ") ÷ " + divisor.name();
        }
        return answer(dates, groups, left, right, expr, label);
    }

    private static String normalize(String body) {
        var sourceText = body.replaceFirst("^的", "").replaceFirst("[，,]?(?:是多少|的差额|的差|算一下)$", "");
        if (sourceText.matches(".+(?:减去|加上|乘以).+")) {
            body = sourceText;
        }
        return body;
    }

    private boolean compatible(
            java.util.regex.Matcher parts, String op, Metric left, Metric right) {
        if ("*".equals(op)
                ? !parts.group(1).endsWith("合计") || !parts.group(3).endsWith("合计")
                : !left.unit().equals(right.unit())) {
            return false;
        }
        var a = source.model().caliber(left.defaultCaliber()).orElseThrow();
        var b = source.model().caliber(right.defaultCaliber()).orElseThrow();
        if (!java.util.Objects.equals(a.timeField(), b.timeField())) {
            return false;
        }
        return true;
    }

    private ParseOutcome.Understood answer(
            Dates dates,
            List<String> groups,
            Metric left,
            Metric right,
            String expr,
            String label) {
        var q =
                new SemanticQuery(
                        SemanticQuery.VERSION,
                        source.ds().key(),
                        List.of(MetricRef.of(left.key()), MetricRef.of(right.key())),
                        List.of(new SemanticQuery.Derived("calculated_value", expr)),
                        groups.stream().map(SemanticQuery.DimensionRef::of).toList(),
                        null,
                        null,
                        new io.staffos.query.protocol.TimeSpec(
                                null, null, dates.range(), List.of(), null, null),
                        List.of(),
                        null,
                        null);
        source.queries().compile(q, source.model(), source.scope());
        var hints = new ArrayList<String>();
        hints.add("计算：" + label);
        hints.add("时间：" + dates.start() + " 至 " + dates.end());
        for (String key : groups) {
            hints.add("分组：" + source.model().dimension(key).orElseThrow().name());
        }
        return new ParseOutcome.Understood(q, QuestionFrame.fromQuery(q, hints), "rule");
    }
}
