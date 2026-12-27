package io.staffos.agent.nlq;

import io.staffos.common.Scope;
import io.staffos.query.QueryService;
import io.staffos.query.protocol.FilterNode;
import io.staffos.query.protocol.SemanticQuery;
import io.staffos.query.protocol.SemanticQuery.Derived;
import io.staffos.query.protocol.SemanticQuery.MetricRef;
import io.staffos.query.protocol.TimeSpec;
import io.staffos.semantic.model.Dataset;
import io.staffos.semantic.model.Enums.Additivity;
import io.staffos.semantic.model.Enums.AggFunction;
import io.staffos.semantic.model.Metric;
import io.staffos.semantic.model.SemanticModel;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/** 只使用当前数据集有依据的原子量，区分先聚合再相除和单行字段比较。 */
record MeasureRequest(
        Dataset ds, SemanticModel model, Scope scope, QueryService queries, List<Metric> metrics) {
    private static final Pattern EACH =
            Pattern.compile(
                    "^(?:计算|算一算|统计|请问)?每([1-9][0-9]{0,4}|[一二两三四五六七八九]?[十百千万]|[一二两三四五六七八九])(.{1,5}?)(.{2,24}?)(?:中|里|之中)[，,]?(?:平均|约)?(.{2,24}?)(?:了)?(?:几|多少)(.{1,5})$");
    private static final Pattern SPLIT =
            Pattern.compile(
                    "^(?:请)?(?:把|将)?(?:全部|所有|总计的)?(.{2,28}?)(?:合计|总额)?(?:平摊|均摊|平均分摊)(?:到|给|至)(.{2,28}?)(?:上)?[，,](?:平均)?每?一?(.{1,5}?)(?:平均)?(?:花费|是|为)?多少(钱|元|美元|人民币)$");
    private static final Pattern RECORDS =
            Pattern.compile(
                    "^(?:筛选出?|筛出|找出|统计|计算)?(.{2,32}?)(?:的)(.{1,24}?)[，,]?(?:统计|一共|总共|共)?(?:有)?(?:多少|几)(.{1,6})$");
    private static final Pattern RELATIVE = Pattern.compile("^(.{2,24}?)比(.{2,24}?)(少|多|低|高)$");
    private static final Pattern DIRECT =
            Pattern.compile(
                    "^(.{2,24}?)(?:正好|恰好)?(少于|低于|小于|高于|大于|多于|超过|不低于|不超过|不高于|等于|不等于)(.{2,24})$");

    ParseOutcome.@Nullable Understood read(String text, Dates dates, @Nullable Metric count) {
        var body = text.replaceFirst("^" + Pattern.quote(ds.name()) + "的?", "");
        if (count != null) {
            var quantity = perRecord(body, count, dates);
            if (quantity != null) {
                return quantity;
            }
            var price = inclusiveMean(body, count, dates);
            if (price != null) {
                return price;
            }
            var missing = completeness(body, count, dates);
            if (missing != null) {
                return missing;
            }
        }
        var each = EACH.matcher(body);
        if (each.matches()) {
            String unit = each.group(2);
            if (!unit.equals(each.group(5))) {
                return null;
            }
            var numerator = sum(each.group(4).replaceFirst("了$", ""), unit);
            var denominator = sum(each.group(3), unit);
            return quantity(numerator, denominator, scale(each.group(1)), dates);
        }
        var split = SPLIT.matcher(body);
        if (split.matches()) {
            var cost = sum(split.group(1), null);
            String unit = split.group(4);
            if (cost == null
                    || !(unit.equals("钱")
                            ? Set.of("元", "人民币", "CNY", "美元", "USD", "欧元", "EUR")
                                    .contains(cost.unit())
                            : cost.unit().equals(unit)
                                    || Set.of("元", "人民币").contains(unit)
                                            && "CNY".equals(cost.unit()))) {
                return null;
            }
            return ratio(cost, sum(split.group(2), split.group(3)), dates);
        }
        var arithmetic = declared(body, dates, count);
        if (arithmetic != null) {
            return arithmetic;
        }
        return count == null ? null : compare(recordSubject(body, count), dates, count);
    }

    /** 每条业务记录对应的总量。动作与单位须共同指向唯一的可加指标。 */
    private ParseOutcome.@Nullable Understood perRecord(String text, Metric count, Dates dates) {
        if (count.unit().isBlank() || !text.startsWith("平均每" + count.unit())) {
            return null;
        }
        var quantity =
                Pattern.compile(
                                "^平均每"
                                        + Pattern.quote(count.unit())
                                        + "(.{2,24}?)(?:多少|几)(.{1,6})$")
                        .matcher(text);
        if (!quantity.matches()
                || !new SpokenRowLimits(ds, scope, model, metrics).recordKey(count)) {
            return null;
        }
        return ratio(sum(quantity.group(1), quantity.group(2)), count, dates);
    }

    /** 明确把零金额记录也算进分母时，按同一时间角色的金额合计与全部记录数相除。 */
    private ParseOutcome.@Nullable Understood inclusiveMean(
            String body, Metric count, Dates dates) {
        var match =
                Pattern.compile(
                                "^(?:算算|算一下|计算|统计)?的?平均每(.{1,4}?)(.{2,24}?)[，,](?:零金额|金额为零|没收费|未收费|免费)的(?:也|都)(?:算|计)一(.{1,4})$")
                        .matcher(body);
        if (!match.matches()
                || !match.group(1).equals(count.unit())
                || !match.group(3).equals(count.unit())
                || !new SpokenRowLimits(ds, scope, model, metrics).recordKey(count)) {
            return null;
        }
        var amount = sum(match.group(2), null);
        if (amount == null
                || !Set.of("元", "人民币", "CNY", "美元", "USD", "欧元", "EUR").contains(amount.unit())) {
            return null;
        }
        return ratio(amount, count, dates);
    }

    /** 按原字段的空值状态过滤后计数，零属于有效观测。 */
    private ParseOutcome.@Nullable Understood completeness(String text, Metric count, Dates dates) {
        var matched =
                Pattern.compile(
                                "^(.{2,24}?)(为空|空白|没填|未填|缺失|有值|非空|(?:留下了|有)有效数值)的(.{1,18}?)有?(?:几|多少)(.{1,4}?)([，,]零也(?:要)?算)?$")
                        .matcher(text);
        if (!matched.matches()) {
            return null;
        }
        boolean missing = matched.group(2).matches("为空|空白|没填|未填|缺失");
        if (missing && matched.group(5) != null) {
            return null;
        }
        var limits = new SpokenRowLimits(ds, scope, model, metrics);
        if (!limits.recordKey(count)
                || !limits.matchesObject(count, matched.group(3), matched.group(4))) {
            return null;
        }
        var fields =
                ds.fields().stream()
                        .filter(f ->
                                !f.calculated()
                                        && f.sensitivity() <= scope.clearance()
                                        && f.semanticType()
                                                == io.staffos.semantic.model.Enums.SemanticType
                                                        .MEASURE
                                        && matched.group(1).equals(f.description()))
                        .toList();
        if (fields.size() != 1) {
            return null;
        }
        var field = fields.getFirst();
        return answer(
                dates,
                List.of(MetricRef.of(count.key())),
                List.of(),
                FilterNode.leaf(field.key(), "is_null", missing),
                field.description() + (missing ? "为空" : "非空（含零）") + "的" + count.name());
    }

    /** 记录对象可放在比较之前，必须和可见计数对象一致。 */
    private static String recordSubject(String text, Metric count) {
        String noun = count.name().replaceFirst("(?:数量|数)$", "");
        if (noun.length() < 2) {
            return text;
        }
        var m =
                Pattern.compile(
                                "^同一"
                                        + Pattern.quote(noun)
                                        + "(?:中|内|的)?(.+?)的[，,]?(?:统计)?(?:里|中)?(?:一共|共)?(?:有)?(多少|几)(.+)$")
                        .matcher(text);
        return m.matches() ? m.group(1) + "的" + noun + m.group(2) + m.group(3) : text;
    }

    /** 仅当两侧金额、数量和用户指定的计算式能逐项对应时接受解释性长句。 */
    private ParseOutcome.@Nullable Understood declared(
            String body, Dates dates, @Nullable Metric count) {
        var conversion = Pattern.compile("^(.{2,40}?)(?:换算|折合|折算)(?:成|为)?(.{1,8})$").matcher(body);
        if (conversion.matches()) {
            var target = io.staffos.query.protocol.QuantityUnit.parse(conversion.group(2));
            var metric = sum(conversion.group(1), null);
            if (target == null || metric == null) {
                return null;
            }
            var calculation = target.from(metric.key(), metric.unit());
            if (calculation == null) {
                return null;
            }
            return answer(
                    dates,
                    List.of(MetricRef.of(metric.key())),
                    List.of(calculation),
                    null,
                    metric.name() + "由" + metric.unit() + "换算为" + target.label());
        }
        var split =
                Pattern.compile("^(.+?)[，,](?:按|用)(.{2,30}?)除以(.{2,30}?)(?:来?算|计算)?[。]?$")
                        .matcher(body);
        if (split.matches()) {
            var above = sum(total(split.group(2)), null);
            var below = denominator(total(split.group(3)), count);
            if (above == null || below == null || !explained(split.group(1), above, below)) {
                return null;
            }
            return ratio(above, below, dates);
        }
        var per =
                Pattern.compile(
                                "^每一?(.{1,4}?)(.{2,24}?)对应多少(.{2,24}?)(?:[，,]按同一(?:个)?(?:月|周期|期间)总量计算)?$")
                        .matcher(body);
        if (per.matches()) {
            return ratio(sum(per.group(3), null), sum(per.group(2), per.group(1)), dates);
        }
        return null;
    }

    private String total(String name) {
        if (metrics.stream().anyMatch(m -> m.name().equals(name) || m.synonyms().contains(name))) {
            return name;
        }
        return name.replaceFirst("^总", "").replaceFirst("(?:合计|总和)$", "");
    }

    private @Nullable Metric denominator(String name, @Nullable Metric count) {
        var match = sum(name, null);
        if (match == null && count != null && count.name().equals(name)) {
            return count;
        }
        return match;
    }

    private boolean explained(String wording, Metric above, Metric below) {
        if (above.unit().isBlank() || below.unit().isBlank()) {
            return false;
        }
        String a = Pattern.quote(above.name());
        String b = Pattern.quote(below.name());
        String per = "(?:每|平均一)(?:个)?(?:" + b + "|" + Pattern.quote(below.unit()) + ")";
        String amount = above.name().replaceFirst(Pattern.quote(above.unit()) + "数?$", "");
        String spoken =
                amount.length() >= 2
                        ? Pattern.quote(amount) + "(?:了)?(?:几|多少)" + Pattern.quote(above.unit())
                        : a;
        return wording.matches(per + "(?:的|要付多少|平均|平均能|平均有|平均每)?(?:" + a + "|" + spoken + ")")
                || amount.length() >= 2
                        && !amount.equals(above.name())
                        && metrics.stream()
                                .noneMatch(m ->
                                        !m.equals(above)
                                                && m.unit().equals(above.unit())
                                                && m.name().startsWith(amount.substring(0, 1)))
                        && wording.matches(
                                "一"
                                        + Pattern.quote(below.unit())
                                        + "平均(?:能|可)?"
                                        + "(?:"
                                        + Pattern.quote(amount)
                                        + "|"
                                        + Pattern.quote(amount.substring(0, 1))
                                        + ")(?:几|多少)"
                                        + Pattern.quote(above.unit()))
                || wording.matches(
                        "一"
                                + Pattern.quote(below.unit())
                                + "平均(?:有)?多少"
                                + Pattern.quote(above.unit()));
    }

    private static int scale(String word) {
        String factors = "十百千万";
        int i = factors.indexOf(word.charAt(word.length() - 1));
        if (i < 0) {
            return TimePhrases.number(word);
        }
        int n = word.length() == 1 ? 1 : TimePhrases.number(word.substring(0, 1));
        return n * List.of(10, 100, 1000, 10000).get(i);
    }

    /** 可省略已经明确的单位后缀，但动作必须完整对应，且同单位下只能有一个候选。 */
    private @Nullable Metric sum(String term, @Nullable String unit) {
        var matching =
                metrics.stream()
                        .filter(m -> unit == null || unit.equals(m.unit()))
                        .filter(m ->
                                m.name().equals(term)
                                        || m.synonyms().contains(term)
                                        || unit != null && abbreviation(m.name(), term, unit))
                        .toList();
        if (matching.size() != 1) {
            return null;
        }
        var m = matching.getFirst();
        var c = model.caliber(m.defaultCaliber()).orElseThrow();
        var a = c.aggregation();
        if (a == null
                || a.fn() != AggFunction.SUM
                || c.additivity() != Additivity.ADDITIVE
                || !c.filters().isEmpty()
                || !ds.key().equals(c.dataset())
                || !Objects.equals(c.timeField(), ds.timeField())
                || m.unit().isBlank()
                || !m.key().matches("[\\p{L}_][\\p{L}\\p{N}_]*")) {
            return null;
        }
        return m;
    }

    private static boolean abbreviation(String name, String term, String unit) {
        var suffix = Pattern.compile("(?:的)?(?:" + Pattern.quote(unit) + "数?|数量|数)$");
        var base = suffix.matcher(name).replaceFirst("");
        return base.length() >= 2 && base.equals(suffix.matcher(term).replaceFirst(""));
    }

    private ParseOutcome.@Nullable Understood ratio(
            @Nullable Metric above, @Nullable Metric below, Dates dates) {
        if (above == null || below == null || above.equals(below)) {
            return null;
        }
        var published = Ratio.equivalent(above.key(), below.key(), model, scope);
        if (published.isPresent()) {
            var metric = published.get();
            return answer(
                    dates, List.of(MetricRef.of(metric.key())), List.of(), null, metric.name());
        }
        return answer(
                dates,
                List.of(MetricRef.of(above.key()), MetricRef.of(below.key())),
                List.of(
                        new Derived(
                                QuestionFrame.RATIO_COLUMN,
                                "ratio(" + above.key() + ", " + below.key() + ")")),
                null,
                above.name() + " ÷ " + below.name());
    }

    /** 明确询问每 N 个单位的数量时，即使 N 为 1 也应保留原单位，不能转为百分比。 */
    private ParseOutcome.@Nullable Understood quantity(
            @Nullable Metric above, @Nullable Metric below, int n, Dates dates) {
        if (above == null || below == null || above.equals(below) || n < 1 || n > 10000) {
            return null;
        }
        var result = new Derived("per_quantity", above.key() + " * " + n + ".0 / " + below.key());
        String label = above.name() + " ÷ " + below.name() + " × " + n;
        return answer(
                dates,
                List.of(MetricRef.of(above.key()), MetricRef.of(below.key())),
                List.of(result),
                null,
                label);
    }

    private ParseOutcome.@Nullable Understood compare(String text, Dates dates, Metric count) {
        var request = RECORDS.matcher(text);
        if (!request.matches() || !count.unit().equals(request.group(3))) {
            return null;
        }
        String object = request.group(2);
        var candidates =
                RecordTable.of(model, scope).stream()
                        .filter(t ->
                                t.dataset().key().equals(ds.key()) && t.count().equals(count.key()))
                        .filter(t ->
                                t.nouns().stream()
                                        .anyMatch(n ->
                                                n.equals(object)
                                                        || object.length() >= 2
                                                                && n.endsWith(object)))
                        .toList();
        if (candidates.size() != 1) {
            return null;
        }
        var relative = RELATIVE.matcher(request.group(1));
        var direct = DIRECT.matcher(request.group(1));
        boolean reversed = relative.matches();
        if (!reversed && !direct.matches()) {
            return null;
        }
        var left = sum(reversed ? relative.group(1) : direct.group(1), null);
        var right = sum(reversed ? relative.group(2) : direct.group(3), null);
        if (left == null
                || right == null
                || left.equals(right)
                || !left.unit().equals(right.unit())) {
            return null;
        }
        String op =
                switch (reversed ? relative.group(3) : direct.group(2)) {
                    case "少", "低", "少于", "低于", "小于" -> "lt_field";
                    case "等于" -> "eq_field";
                    case "不等于" -> "ne_field";
                    case "不低于" -> "gte_field";
                    case "不高于", "不超过" -> "lte_field";
                    default -> "gt_field";
                };
        String first = column(left);
        String second = column(right);
        var filter = FilterNode.leaf(first, op, second);
        return answer(
                dates,
                List.of(MetricRef.of(count.key())),
                List.of(),
                filter,
                "逐条比较" + request.group(1) + "，统计" + count.name());
    }

    private String column(Metric metric) {
        var c = model.caliber(metric.defaultCaliber()).orElseThrow();
        return Objects.requireNonNull(c.aggregation()).field();
    }

    private ParseOutcome.Understood answer(
            Dates dates,
            List<MetricRef> refs,
            List<Derived> calculated,
            @Nullable FilterNode filter,
            String label) {
        var q =
                new SemanticQuery(
                        SemanticQuery.VERSION,
                        ds.key(),
                        refs,
                        calculated,
                        List.of(),
                        filter,
                        null,
                        new TimeSpec(null, null, dates.range(), List.of(), null, null),
                        List.of(),
                        null,
                        null);
        queries.compile(q, model, scope);
        var hints = List.of("计算：" + label, "时间：" + dates.start() + " 至 " + dates.end());
        return new ParseOutcome.Understood(q, QuestionFrame.fromQuery(q, hints), "rule");
    }
}
