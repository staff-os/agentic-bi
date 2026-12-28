package io.staffos.agent.nlq;

import io.staffos.query.protocol.FilterNode;
import io.staffos.query.protocol.SemanticQuery;
import io.staffos.query.protocol.TimeSpec;
import io.staffos.semantic.model.Dimension;
import io.staffos.semantic.model.Metric;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/** 按句法把动作、记录对象和集合组合起来。没有归属的限定不能删除。 */
record SpokenClauses(SpokenCalculations source) {
    private static final Pattern PAIRS =
            Pattern.compile(
                    "^([^，,]{1,30}的[^，,]{1,24})[，,]?(?:以及|或者|和|与|或)([^，,]{1,30}的[^，,]{1,24}?)(?:[，,](?:合在一起|合并后|加起来|一起|合起来)?|(?:合起来|合在一起|合并后|加起来)[，,]?|(?:这)?(?:两|二|2)(?:项|组|种组合|个组合)(?:的|合计|总计)?)(.+)$");
    private static final Pattern DURING =
            Pattern.compile("^(?:在)?的?([^，,]{1,24}?)(?:里|中|内)[，,]([^，,]{1,20}?)时(?:又|还|共)?(.+)$");
    private static final Pattern TITLE = Pattern.compile("^(?:给|为|对)?《([^《》]{1,32})》的?(.+)$");
    private static final Pattern REORDER =
            Pattern.compile("^(.{2,16}?)(?:合计|一共|总计|总共|共)?(.{2,8}?)了?多少(?:钱|元|块钱)$");
    private static final Pattern AMOUNT = Pattern.compile("^(.{2,12}?)了?多少(.{2,16})$");

    static boolean supports(String text) {
        if (text.matches(
                ".*(?:全量|总和|空缺|填了|已填|为零|等于零|是零|不为零|正好为|没值|未记录|已记录|没有登记|没有填写|未登记|没登记|合起来|之比|乘上|×|减总|减掉|加权).*")) {
            return true;
        }
        return text.matches(
                ".*(?:平均|均值|占|除以|率|几成|比重|加上|减去|乘以|平摊|均摊|每.+中|计算|比|低于|高于|超过|少于|多于|换算|折合|对应|扣减|等于|为空|空白|没填|未填|有值|非空|有效数值|缺失|或|以外|之外|多少|几|合计|合在一起|差额|前者|后者|加起来).*");
    }

    static boolean paired(String text) {
        if (text.length() > 160 || !text.contains("的")) {
            return false;
        }
        var pair = PAIRS.matcher(text.replaceFirst("^[^，,]{1,24}[，,](?!和|与|或|以及)", ""));
        return (PAIRS.matcher(text).matches() || pair.matches())
                && text.matches(".*(?:合在一起|合起来|合并后|加起来|一起|合计|总和|合并算|总计|多少|几).*");
    }

    private record Term(Dimension dimension, String value) {
        FilterNode filter() {
            return FilterNode.leaf(dimension.key(), "eq", value);
        }

        String label() {
            return dimension.name() + "为" + value;
        }
    }

    private record Pair(Term first, Term second) {
        FilterNode filter() {
            return FilterNode.and(List.of(first.filter(), second.filter()));
        }

        String label() {
            return "（" + first.label() + "且" + second.label() + "）";
        }
    }

    ParseOutcome.@Nullable Understood read(String text, Dates dates) {
        String body = text.replaceFirst("^" + Pattern.quote(source.ds().name()) + "[的，,]?", "");
        var pairs = PAIRS.matcher(body.replaceFirst("^(?:只看|仅看|只算|只合计|仅统计|只统计)", ""));
        if (pairs.matches()) {
            var metric = total(pairs.group(3));
            if (metric == null) {
                return null;
            }
            var a = pair(pairs.group(1));
            var b = pair(pairs.group(2));
            if (a == null
                    || b == null
                    || !a.first.dimension.equals(b.first.dimension)
                    || !a.second.dimension.equals(b.second.dimension)
                    || a.equals(b)) {
                return null;
            }
            return answer(
                    dates,
                    metric,
                    FilterNode.or(List.of(a.filter(), b.filter())),
                    a.label() + "或" + b.label());
        }
        return qualified(text, body, dates);
    }

    private ParseOutcome.@Nullable Understood qualified(String text, String body, Dates dates) {
        var during = DURING.matcher(body);
        if (during.matches()) {
            var metric = total(during.group(3));
            if (metric == null) {
                return null;
            }
            var a = value(during.group(1), true);
            var b = value(during.group(2), false);
            if (a == null || b == null || a.dimension.equals(b.dimension)) {
                return null;
            }
            var both = new Pair(a, b);
            return answer(dates, metric, both.filter(), both.label());
        }
        var title = TITLE.matcher(body);
        if (title.matches()) {
            var metric = total(title.group(2));
            if (metric == null) {
                return null;
            }
            var term = value(title.group(1), false);
            return term == null ? null : answer(dates, metric, term.filter(), term.label());
        }
        var count = source.count();
        if (count != null && record(body, count, !body.equals(text))) {
            return answer(dates, count, null, "按记录计数");
        }
        if (!body.equals(text) && body.matches(".*(?:多少|几).*")) {
            var metric = total(body);
            if (metric != null) {
                return answer(dates, metric, null, "按原口径合计");
            }
        }
        return null;
    }

    private boolean record(String body, Metric count, boolean named) {
        String unit = count.unit();
        if (!body.endsWith(unit)
                || unit.isBlank()
                || !new SpokenRowLimits(
                                source.ds(), source.scope(), source.model(), source.metrics())
                        .recordKey(count)) {
            return false;
        }
        var noun = count.name().replaceFirst("(?:数量|数)$", "");
        String sourceName = source.ds().name();
        String how = "(?:一共|总共|共)?有?(?:多少|几)" + Pattern.quote(unit);
        if (named
                && noun.equals(unit)
                && body.matches("(?:一共|总共|共)?(?:发生|开展|开)了?(?:多少|几)" + Pattern.quote(unit))) {
            return true;
        }
        if (noun.length() < 2) {
            return false;
        }
        for (int split = 2; split <= sourceName.length() - 2; split++) {
            String reversed =
                    sourceName.substring(split) + "的" + sourceName.substring(0, split) + noun;
            if (body.matches(Pattern.quote(reversed) + how)) {
                return true;
            }
        }
        return false;
    }

    /** 可移动的动词和对象必须重新组成已发布名称。不能只凭金额单位选列。 */
    private @Nullable Metric total(String text) {
        String term =
                text.replaceFirst("^(?:一共|总共|共计|合计|共)", "")
                        .replaceFirst("(?:合计|总和|总计|合并算|合并统计|合起来|加起来)$", "");
        var order = REORDER.matcher(term);
        var action = AMOUNT.matcher(term);
        var found = new ArrayList<Metric>();
        for (var m : source.metrics()) {
            if (!source.summable(m)) {
                continue;
            }
            String unit = SpokenMetrics.unit(m);
            if (m.name().equals(term)
                    || !unit.isBlank()
                            && term.matches(
                                    Pattern.quote(m.name())
                                            + "(?:一共|合计|总计)?(?:是|有)?多少"
                                            + Pattern.quote(unit))
                    || m.synonyms().contains(term)
                    || quantified(m, term, unit)
                    || "元".equals(unit)
                            && (order.matches() && m.name().equals(order.group(2) + order.group(1))
                                    || action.matches()
                                            && m.name()
                                                    .equals(action.group(1) + action.group(2)))) {
                found.add(m);
            }
        }
        return found.size() == 1 ? found.getFirst() : null;
    }

    private static boolean quantified(Metric metric, String text, String unit) {
        String stem = SpokenMetrics.action(metric.name(), unit);
        return stem.length() >= 2
                && !stem.equals(metric.name())
                && text.matches(Pattern.quote(stem) + "了?(?:几|多少)" + Pattern.quote(unit));
    }

    private @Nullable Pair pair(String body) {
        String[] parts = body.split("的", -1);
        if (parts.length != 2 || parts[0].isBlank() || parts[1].isBlank()) {
            return null;
        }
        var first = value(parts[0], false);
        var second = value(parts[1], true);
        return first == null || second == null || first.dimension.equals(second.dimension)
                ? null
                : new Pair(first, second);
    }

    /** 允许取值后复述来源主题。原样和去掉主题都能绑定时拒绝。 */
    private @Nullable Term value(String text, boolean withSubject) {
        if (source.dimensions().size() > 8 || text.isBlank()) {
            return null;
        }
        var spellings = new ArrayList<String>();
        spellings.add(text);
        String dataset = source.ds().name();
        if (withSubject) {
            for (int i = 2; i <= Math.min(dataset.length(), text.length() - 1); i++) {
                if (text.endsWith(dataset.substring(0, i))) {
                    spellings.add(text.substring(0, text.length() - i));
                }
            }
        }
        Term match = null;
        for (var dim : source.dimensions()) {
            var options = spellings.stream().map(dim::normalize).distinct().toList();
            var hit =
                    source.queries()
                            .values(
                                    dim.key(),
                                    source.ds(),
                                    source.model(),
                                    source.scope(),
                                    options);
            if (hit.isEmpty() || !hit.get().complete()) {
                return null;
            }
            for (String v : hit.get().values()) {
                if (!options.contains(v) || match != null) {
                    return null;
                }
                match = new Term(dim, v);
            }
        }
        return match;
    }

    private ParseOutcome.Understood answer(
            Dates dates, Metric metric, @Nullable FilterNode filter, String label) {
        var query =
                new SemanticQuery(
                        SemanticQuery.VERSION,
                        source.ds().key(),
                        List.of(SemanticQuery.MetricRef.of(metric.key())),
                        List.of(),
                        List.of(),
                        filter,
                        null,
                        new TimeSpec(null, null, dates.range(), List.of(), null, null),
                        List.of(),
                        null,
                        null);
        source.queries().compile(query, source.model(), source.scope());
        var hints =
                List.of(
                        "指标：" + metric.name(),
                        "范围：" + label,
                        "时间：" + dates.start() + " 至 " + dates.end());
        return new ParseOutcome.Understood(query, QuestionFrame.fromQuery(query, hints), "rule");
    }
}
