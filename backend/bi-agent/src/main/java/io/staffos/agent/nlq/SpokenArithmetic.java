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

    private static final Pattern SPECIFIED_UNIT =
            Pattern.compile("(?:过程中|期间)?(?:减少|相差|减轻|差)了?多少([\\p{L}\\p{M}]{1,6})");
    private static final Pattern OPERANDS =
            Pattern.compile("(?:比较|对比|计算)?的?总(.{2,24}?)[和与、]总(.{2,24})");
    private static final Pattern REFERENCE = Pattern.compile("(前者|后者)(?:减去?|扣减)(前者|后者)");
    private static final Pattern DIFFERENCE =
            Pattern.compile("^(?:根据|用|按)?(.{2,24}?)(?:减去|扣减)(.{2,24}?)(?:计算|求|算)(?:两者的?)?差额$");
    private static final Pattern TOTALS =
            Pattern.compile(
                    "^总(.{2,24}?)(?:减去?|扣减|减掉)总(.{2,24}?)(?:[，,](?:差|相差|剩|还剩|结果是)(?:多少|几)(.{1,8}))?$");

    /** 先校验指代和显式算式，再用已绑定的标识生成计算。 */
    ParseOutcome.@Nullable Understood declared(String text, Dates dates) {
        String body =
                text.replaceFirst("^" + Pattern.quote(source.ds().name()) + "[，,的]?", "")
                        .replaceFirst("[。]$", "");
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
        var clauses = body.split("[？?，,]", -1);
        var order = REFERENCE.matcher(clauses[clauses.length - 1]);
        if (order.matches()) {
            return referenced(clauses, order, dates);
        }
        var expression = SpokenExpression.read(body);
        if (expression != null && expression.name() != null) {
            return evaluate(expression, dates, List.of());
        }
        var diff = DIFFERENCE.matcher(body);
        return diff.matches()
                ? difference(source.measure(diff.group(1)), source.measure(diff.group(2)), dates)
                : null;
    }

    /** 指代顺序、量纲和两个被引用的合计各自校验，不能忽略额外条件。 */
    private ParseOutcome.@Nullable Understood referenced(
            String[] clauses, java.util.regex.Matcher order, Dates dates) {
        if (clauses.length < 2 || clauses.length > 3 || order.group(1).equals(order.group(2))) {
            return null;
        }
        var operands = OPERANDS.matcher(clauses[clauses.length - 2]);
        if (!operands.matches()) {
            return null;
        }
        var first = total(operands.group(1));
        var second = total(operands.group(2));
        if (clauses.length == 3) {
            var unit = SPECIFIED_UNIT.matcher(clauses[0]);
            if (first == null
                    || !unit.matches()
                    || !unit.group(1).equals(SpokenMetrics.unit(first))) {
                return null;
            }
        }
        return order.group(1).equals("前者")
                ? difference(first, second, dates)
                : difference(second, first, dates);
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
        var parts = SpokenExpression.read(normalize(body));
        return parts == null ? null : evaluate(parts, dates, groups);
    }

    private ParseOutcome.@Nullable Understood evaluate(
            SpokenExpression parts, Dates dates, List<String> groups) {
        String op = parts.symbol();
        var left = source.measure(parts.left().replaceFirst("合计$", ""));
        var right = source.measure(parts.right().replaceFirst("合计$", ""));
        if (left == null
                || right == null
                || left.equals(right)
                || !source.summable(left)
                || !source.summable(right)) {
            return null;
        }
        if (!parts.validDefinition(source.metrics(), left, right)
                || !compatible(parts, op, left, right)
                || parts.name() != null && (!source.plainSum(left) || !source.plainSum(right))) {
            return null;
        }
        String expr = left.key() + " " + op + " " + right.key();
        String label = left.name() + " " + op + " " + right.name();
        if (parts.divisor() != null) {
            var divisor = source.measure(parts.divisor());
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
        return sourceText;
    }

    private boolean compatible(SpokenExpression parts, String op, Metric left, Metric right) {
        if ("*".equals(op)
                ? !parts.left().endsWith("合计") || !parts.right().endsWith("合计")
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
