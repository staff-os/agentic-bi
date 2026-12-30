package io.staffos.agent.nlq;

import io.staffos.language.Vocabulary;
import io.staffos.query.protocol.FilterNode;
import io.staffos.query.protocol.SemanticQuery;
import io.staffos.semantic.model.Dimension;
import io.staffos.semantic.model.Metric;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/** 将同一份授权数据的范围、分组、汇总后门槛和排名分层绑定。每一步都必须完整消费其分句。 */
record ScopedReport(CatalogRequest request) {
    private static final Vocabulary LEXICON = Vocabulary.of("request");

    private static final Pattern GROUP =
            Pattern.compile(
                    LEXICON.expand(
                            "^(?:按(?:照)?|各个?|每个?)(.{1,24}?)(?:分别|各自)?(?:{{scope.group}})[，,]?(?:统计|汇总|计算|看|求)?(.{2,52})$"));
    static final Pattern PAIR =
            Pattern.compile(
                    LEXICON.expand(
                            "^(?:{{scope.include}})?([^，,]{2,32}?)(?:以及|或者|和|与|或|、)([^，,]{2,32})$"));
    private static final Pattern RATE =
            Pattern.compile(
                    LEXICON.expand(
                            "^(.{2,24}?)(除以|占[了到]?|÷|是(?=.{2,24}的百分之几$))(.{2,24}?)(?:的?(?:{{scope.ratio}}))?(?:是多少|多少)?$"));
    private static final Pattern LIMIT =
            Pattern.compile(
                    LEXICON.expand("[，,](?:只|仅)?(?:{{scope.rank}})?(最高|最多|最低|最少|前)的?(")
                            + EditPeriod.NUMBER
                            + LEXICON.expand(")(?:{{scope.counter}})?$"));
    private static final Pattern MIN =
            Pattern.compile(
                    LEXICON.expand(
                            "[，,](?:只|仅)?(?:{{scope.select}})?(?:合计|总和|总计|总量|总额)({{threshold.comparator}})([0-9]{1,12}(?:\\.[0-9]{1,6})?)([^的，,]{0,8})(?:的(.{1,24}))?$"));

    ParseOutcome.@Nullable Understood read(String body) {
        body = NamedConditions.joinClauses(body);
        var grouped = GROUP.matcher(body);
        if (grouped.matches()) {
            var dim = request.dimension(grouped.group(1));
            var rate = RATE.matcher(grouped.group(2));
            if (dim != null && rate.matches()) {
                return ratio("", List.of(dim), rate);
            }
        }
        // 用逗号限定条件范围，避免误把原句里未识别的词吞进分母或分组。
        int at = body.replace('，', ',').indexOf(',');
        if (at < 1) {
            return null;
        }
        String prefix = body.substring(0, at);
        String tail = body.substring(at + 1);
        return aggregate(prefix, tail);
    }

    private ParseOutcome.@Nullable Understood aggregate(String prefix, String tail) {
        var rank = LIMIT.matcher(tail);
        Boolean desc = null;
        Integer limit = null;
        if (rank.find()) {
            desc = !rank.group(1).matches("最低|最少");
            limit = EditPeriod.number(rank.group(2));
            if (limit < 1 || limit > 100) {
                return null;
            }
            tail = rank.replaceFirst("");
        }
        var having = MIN.matcher(tail);
        boolean threshold = having.find();
        if (threshold) {
            tail = having.replaceFirst("");
        }
        var group = GROUP.matcher(tail);
        Dimension dimension = null;
        if (group.matches()) {
            dimension = request.dimension(group.group(1));
            if (dimension == null) {
                return null;
            }
            tail = group.group(2);
        }
        if ((threshold || limit != null) && dimension == null) {
            return null;
        }
        var groups = dimension == null ? List.<Dimension>of() : List.of(dimension);
        var rate = RATE.matcher(tail);
        if (rate.matches()) {
            return threshold || limit != null ? null : ratio(prefix, groups, rate);
        }
        var metric =
                request.measure(tail.replaceFirst(LEXICON.expand("^(?:{{scope.request}})"), ""));
        if (metric == null || !request.additive(metric)) {
            return null;
        }
        var post = threshold ? post(having, metric, dimension) : null;
        if (threshold && post == null) {
            return null;
        }
        var filter = filter(prefix);
        return filter == null ? null : request.answer(metric, filter, groups, post, desc, limit);
    }

    private @Nullable FilterNode post(
            java.util.regex.Matcher m, Metric metric, @Nullable Dimension group) {
        if (group == null || m.group(4) != null && !group.equals(request.dimension(m.group(4)))) {
            return null;
        }
        String unit = SpokenMetrics.unit(metric);
        String supplied = m.group(3);
        var value = new BigDecimal(m.group(2));
        if (!supplied.isBlank() && !supplied.equals(unit)) {
            if (!"元".equals(unit) || !"万元".equals(supplied)) {
                return null;
            }
            value = value.movePointRight(4);
        }
        return FilterNode.leaf(metric.key(), RecordPredicate.operator(m.group(1)), value);
    }

    private @Nullable FilterNode filter(String prefix) {
        var src = request.source();
        var named = NamedConditions.read(prefix, src.dimensions());
        if (named != null) {
            return NamedConditions.verified(named, src) ? named : null;
        }
        if (prefix.matches(".*(?:[=为]|等于|不等|而且|并且|且).*")) {
            return null;
        }
        var pair = PAIR.matcher(prefix);
        if (pair.matches() && !prefix.matches(LEXICON.expand("^(?:{{scope.exclude}}).*"))) {
            var matched = new PairedReading(request).phrase(prefix);
            if (matched != null) {
                return matched;
            }
        }
        return request.selection(prefix);
    }

    private ParseOutcome.@Nullable Understood ratio(
            String prefix, List<Dimension> groups, java.util.regex.Matcher rate) {
        var src = request.source();
        var a = request.measure(rate.group(1));
        var b = request.measure(rate.group(3));
        if (a == null
                || b == null
                || a.equals(b)
                || !src.summable(a)
                || !src.summable(b)
                || !src.plainSum(a)
                || !src.plainSum(b)
                || !a.unit().equals(b.unit())) {
            return null;
        }
        var left = src.model().caliber(a.defaultCaliber()).orElseThrow();
        var right = src.model().caliber(b.defaultCaliber()).orElseThrow();
        if (!Objects.equals(left.timeField(), right.timeField())) {
            return null;
        }
        var plan = src.division(a, b, null);
        var filter = prefix.isEmpty() ? null : filter(prefix);
        if (plan == null || !prefix.isEmpty() && filter == null) {
            return null;
        }
        var parsed =
                src.query(
                        plan,
                        request.dates(),
                        groups.stream().map(Dimension::key).toList(),
                        false,
                        false);
        var q = parsed.query();
        if (filter == null) {
            return parsed;
        }
        var query =
                new SemanticQuery(
                        q.version(),
                        q.dataset(),
                        q.metrics(),
                        q.derived(),
                        q.dimensions(),
                        filter,
                        null,
                        q.time(),
                        q.orderBy(),
                        q.limit(),
                        q.options());
        src.queries().compile(query, src.model(), src.scope());
        var hints = new ArrayList<>(parsed.frame().understood());
        hints.add("共同条件：" + request.describe(filter));
        return new ParseOutcome.Understood(query, QuestionFrame.fromQuery(query, hints), "rule");
    }
}
