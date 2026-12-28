package io.staffos.agent.nlq;

import io.staffos.query.protocol.QuantityUnit;
import io.staffos.query.protocol.SemanticQuery.Projection;
import io.staffos.semantic.model.Enums.AggFunction;
import io.staffos.semantic.model.Metric;
import java.util.List;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/** “逐行相乘后求和”与“两个合计相乘”不可互换。只使用明确的单价口径与数量单位。 */
record SpokenPricing(SpokenCalculations source) {
    private static final Pattern PRICE =
            Pattern.compile(
                    "^(?:按|将|把)?(?:逐行|每(?:一)?(?:行|条|笔)(?:记录)?的?)(.{2,24}?)(?:乘以|乘上|乘|×)(?:同一行的?|该行的?)?(.{2,24}?)(?:除以([1-9][0-9]{0,6}))?[，,]?(?:后|之后)?(?:再|然后)?(?:合计|汇总|求和|加总|加起来)[。]?$");
    private static final Pattern FRACTION =
            Pattern.compile("^(.{2,24}?)[与和、](.{2,24}?)的(?:合计|总额|总量)(?:之比|的比值)[。]?$");

    ParseOutcome.@Nullable Understood read(String text, Dates dates) {
        var fraction = FRACTION.matcher(text);
        if (fraction.matches()) {
            return fraction(fraction, dates);
        }
        var avg =
                Pattern.compile("^(.{2,24}?)的?加权(?:平均值?|均价)[，,](?:权重(?:为|用|是)|按)(.{2,24}?)(?:加权)?$")
                        .matcher(text);
        if (avg.matches()) {
            return pricing(
                    source.measure(avg.group(1)), source.measure(avg.group(2)), dates, true, null);
        }
        var match = PRICE.matcher(pricedRecord(text));
        if (!match.matches()) {
            return null;
        }
        var left = source.measure(match.group(1));
        var right = source.measure(match.group(2));
        if (left == null || right == null) {
            return null;
        }
        return left.unit().contains("/")
                ? pricing(left, right, dates, false, match.group(3))
                : pricing(right, left, dates, false, match.group(3));
    }

    private String pricedRecord(String text) {
        // 逐对象运算只在当前记录键与对象能唯一对应时归为同行计算。
        var count = source.count();
        if (count == null
                || !new SpokenRowLimits(
                                source.ds(), source.scope(), source.model(), source.metrics())
                        .recordKey(count)) {
            return text;
        }
        String subject = count.name().replaceFirst("(?:数量|数)$", "");
        if (subject.length() < 2) {
            return text;
        }
        String wording =
                "(?:一)?(?:" + Pattern.quote(count.unit()) + "|张|条)?" + Pattern.quote(subject);
        return text.replaceFirst("^(?:把|将)?每" + wording + "(?:的|按)?", "逐行")
                .replaceFirst("^每一?条记录(?:的|按)?", "逐行");
    }

    private ParseOutcome.@Nullable Understood pricing(
            @Nullable Metric price,
            @Nullable Metric amount,
            Dates dates,
            boolean weighted,
            @Nullable String divisor) {
        if (price == null
                || amount == null
                || amount.equals(price)
                || !sameTime(price, amount)
                || !source.plainSum(amount)) {
            return null;
        }
        var units = price.unit().split("/", -1);
        if (units.length != 2) {
            return null;
        }
        var rate = source.model().caliber(price.defaultCaliber()).orElseThrow().aggregation();
        if (rate == null || rate.fn() != AggFunction.AVG) {
            return null;
        }
        var scale = QuantityUnit.pricing(amount.unit(), units[1]);
        if (scale == null
                || divisor != null
                        && (long) Integer.parseInt(divisor) * scale.numerator()
                                != scale.denominator()) {
            return null;
        }
        var projection =
                new Projection(weighted ? "weighted_price" : "row_cost", rate.field(), price.key());
        String label =
                weighted
                        ? price.name() + "按" + amount.name() + "加权（只取同时有值的行，负权或合计权重为零时不计算）"
                        : amount.name()
                                + " × "
                                + price.name()
                                + "（按"
                                + units[1]
                                + "逐行计价后求和，跳过任一项为空的行）";
        var plan = new SpokenCalculations.Plan(amount, projection, null, null, label);
        return source.query(plan, dates, List.of(), false, false);
    }

    private ParseOutcome.@Nullable Understood fraction(
            java.util.regex.Matcher fraction, Dates dates) {
        var a = source.measure(fraction.group(1));
        var b = source.measure(fraction.group(2));
        if (a == null
                || b == null
                || !a.unit().equals(b.unit())
                || a.unit().isBlank()
                || !source.summable(a)
                || !source.summable(b)
                || !source.plainSum(a)
                || !source.plainSum(b)
                || !sameTime(a, b)) {
            return null;
        }
        var plan = source.division(a, b, null);
        return plan == null ? null : source.query(plan, dates, List.of(), false, false);
    }

    private boolean sameTime(Metric a, Metric b) {
        var x = source.model().caliber(a.defaultCaliber()).orElseThrow();
        var y = source.model().caliber(b.defaultCaliber()).orElseThrow();
        return java.util.Objects.equals(x.timeField(), y.timeField());
    }
}
