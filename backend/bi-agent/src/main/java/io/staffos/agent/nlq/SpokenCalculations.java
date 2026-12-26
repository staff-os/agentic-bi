package io.staffos.agent.nlq;

import io.staffos.common.Scope;
import io.staffos.query.QueryService;
import io.staffos.query.protocol.SemanticQuery;
import io.staffos.query.protocol.SemanticQuery.MetricRef;
import io.staffos.query.protocol.SemanticQuery.OrderBy;
import io.staffos.query.protocol.SemanticQuery.Projection;
import io.staffos.semantic.model.Dataset;
import io.staffos.semantic.model.Dimension;
import io.staffos.semantic.model.Enums.AggFunction;
import io.staffos.semantic.model.Metric;
import io.staffos.semantic.model.SemanticModel;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/** 从数据目录构造完整的计算请求，未被解释的限定词不能被丢掉。 */
record SpokenCalculations(
        Dataset ds,
        SemanticModel model,
        Scope scope,
        QueryService queries,
        List<Metric> metrics,
        List<Dimension> dimensions,
        @Nullable Metric count) {
    private record Selection(Dimension dimension, String value) {}

    private record Plan(
            Metric base,
            @Nullable Projection projection,
            @Nullable Metric denominator,
            @Nullable Selection filter,
            String label) {}

    ParseOutcome.@Nullable Understood read(String text, Dates dates) {
        if (!text.matches(".*(?:平均|占|除以|率).*") || text.contains("平均每")) {
            return null;
        }
        String body = text.replaceFirst("(?:是多少|多少|怎么样)$", "");
        boolean top = body.endsWith("最长") || body.endsWith("最高") || body.endsWith("最大");
        boolean rank = body.endsWith("从高到低排") || body.endsWith("降序排列");
        if (top || rank) {
            body = body.replaceFirst("[，,]?(?:最长|最高|最大|从高到低排|降序排列)$", "");
        }
        var groups = new ArrayList<String>();
        body = group(body, top, groups);
        if ((top || rank) && groups.isEmpty()) {
            return null;
        }
        body = body.replaceFirst("^" + Pattern.quote(ds.name()) + "的?", "");
        String[] requests = body.split("(?:以及|和|及|、|，)", -1);
        if (requests.length == 2 && body.contains("平均") && !top && !rank) {
            return combined(requests, dates, groups);
        }
        var plan = plan(body);
        if (plan == null) {
            return null;
        }
        return query(plan, dates, groups, top, rank);
    }

    private String group(String body, boolean top, List<String> groups) {
        for (var dim : dimensions) {
            var name = Pattern.quote(dim.name());
            if (top
                    && dim.name().endsWith("组")
                    && dimensions.stream().filter(d -> d.name().endsWith("组")).count() == 1) {
                name = "(?:" + name + "|组)";
            }
            var match =
                    Pattern.compile(
                                    "^(?:"
                                            + (top ? "哪个|哪种" : "各个|每个|各|按")
                                            + ")"
                                            + name
                                            + "(?:的|统计)?")
                            .matcher(body);
            if (match.find()) {
                groups.add(dim.key());
                body = match.replaceFirst("");
                break;
            }
        }
        return body;
    }

    /** 只组合一项均值和一项明确的同源求和，不能把其中一项的条件擅自用于另一项。 */
    private ParseOutcome.@Nullable Understood combined(
            String[] parts, Dates dates, List<String> groups) {
        int index = parts[0].contains("平均") ? 0 : 1;
        var avg = average(parts[index]);
        String total = parts[1 - index];
        var sum = measure(total.replaceFirst("(?:合计|总计|总额|总和)$", ""));
        if (avg == null
                || avg.filter() != null
                || sum == null
                || !plainSum(sum)
                || !total.matches(".*(?:合计|总计|总额|总和)$")) {
            return null;
        }
        var parsed = query(avg, dates, groups, false, false);
        var q = parsed.query();
        var refs = new ArrayList<>(q.metrics());
        refs.add(1 - index, MetricRef.of(sum.key()));
        var combined =
                new SemanticQuery(
                        q.version(),
                        q.dataset(),
                        refs,
                        q.derived(),
                        q.dimensions(),
                        q.filters(),
                        q.having(),
                        q.time(),
                        q.orderBy(),
                        q.limit(),
                        q.options());
        queries.compile(combined, model, scope);
        var hints = new ArrayList<>(parsed.frame().understood());
        hints.add("合计：" + sum.name());
        return new ParseOutcome.Understood(combined, parsed.frame().withUnderstood(hints), "rule");
    }

    private ParseOutcome.Understood query(
            Plan plan, Dates dates, List<String> groups, boolean top, boolean rank) {
        var select = plan.filter();
        Map<String, List<String>> filters =
                select == null
                        ? Map.of()
                        : Map.of(select.dimension().key(), List.of(select.value()));
        var denom = plan.denominator();
        var base = plan.base();
        var keys = denom == null ? List.of(base.key()) : List.of(base.key(), denom.key());
        var frame =
                new QuestionFrame(
                        keys,
                        groups,
                        filters,
                        Map.of(),
                        List.of(),
                        dates,
                        null,
                        null,
                        null,
                        null,
                        denom == null ? null : QuestionFrame.RATIO,
                        top ? 1 : null,
                        false,
                        null,
                        List.of(),
                        Extra.NONE);
        var q = frame.toQuery();
        var projection = plan.projection();
        var refs = new ArrayList<MetricRef>();
        refs.add(new MetricRef(base.key(), null, null, projection));
        if (denom != null) {
            refs.add(MetricRef.of(denom.key()));
        }
        var field = projection == null ? base.key() : Projection.COLUMN;
        List<SemanticQuery.Derived> derived =
                denom == null
                        ? List.of()
                        : List.of(
                                new SemanticQuery.Derived(
                                        QuestionFrame.RATIO_COLUMN,
                                        "ratio(" + field + ", " + denom.key() + ")"));
        var order =
                rank || top
                        ? List.of(
                                new OrderBy(
                                        denom == null ? field : QuestionFrame.RATIO_COLUMN, true))
                        : List.<OrderBy>of();
        var query =
                new SemanticQuery(
                        q.version(),
                        ds.key(),
                        refs,
                        derived,
                        q.dimensions(),
                        q.filters(),
                        null,
                        q.time(),
                        order,
                        q.limit(),
                        q.options());
        queries.compile(query, model, scope);
        List<String> hints = new ArrayList<>();
        hints.add("计算：" + plan.label());
        if (select != null) {
            hints.add(select.dimension().name() + "：" + select.value());
        }
        for (var key : groups) {
            hints.add("分组：" + model.dimension(key).orElseThrow().name());
        }
        if (top || rank) {
            hints.add(top ? "按计算结果降序取第一名" : "按计算结果降序");
        }
        hints.add("时间：" + dates.start() + " 至 " + dates.end());
        return new ParseOutcome.Understood(query, frame.withUnderstood(hints), "rule");
    }

    private @Nullable Plan plan(String text) {
        if (text.contains("平均")) {
            return average(text);
        }
        if (text.endsWith("率") && !text.contains("占")) {
            return rate(text.substring(0, text.length() - 1));
        }
        var parts = text.split("占|除以", -1);
        if (parts.length != 2) {
            return null;
        }
        String right =
                parts[1].replaceFirst("的?(?:百分比|比例|多少|占比)$", "")
                        .replaceFirst("^全部", "")
                        .replaceFirst("的$", "");
        var denominator = measure(right);
        if (denominator == null && right.endsWith("总量")) {
            denominator = measure(right.substring(0, right.length() - 2));
        }
        if (denominator == null) {
            return null;
        }
        var numerator = measure(parts[0]);
        if (numerator != null) {
            return division(numerator, denominator);
        }
        if (!text.contains("占")) {
            return null;
        }
        String prefix = parts[0].replaceFirst("的?" + Pattern.quote(right) + "$", "");
        if (prefix.equals(parts[0]) && !right.endsWith("总量")) {
            return null;
        }
        var select = selection(prefix, false);
        return select == null ? null : subset(denominator, select);
    }

    private @Nullable Metric measure(String name) {
        var matches =
                metrics.stream()
                        .filter(m ->
                                m.name().equals(name)
                                        || m.synonyms().contains(name)
                                        || m.name().matches(".+(?:重量|数量|件数|里程|册数)")
                                                && m.name()
                                                        .replaceFirst("(?:重量|数量|件数|里程|册数)$", "总量")
                                                        .equals(name)
                                        || m == count
                                                && m.name().replaceFirst("数$", "").equals(name))
                        .toList();
        return matches.size() == 1 ? matches.getFirst() : null;
    }

    private static @Nullable Plan division(Metric above, Metric below) {
        if (above.equals(below)) {
            return null;
        }
        return new Plan(above, null, below, null, above.name() + " ÷ " + below.name());
    }

    private static Plan subset(Metric base, Selection part) {
        return new Plan(
                base,
                new Projection("subset", part.dimension().key(), part.value()),
                base,
                null,
                part.dimension().name()
                        + "为"
                        + part.value()
                        + "的"
                        + base.name()
                        + " ÷ 全部"
                        + base.name());
    }

    private @Nullable Plan rate(String stem) {
        if (count == null || stem.length() < 2) {
            return null;
        }
        String word = source(stem);
        var noun = count.name().replaceFirst("数$", "").replaceFirst("通话", "电话");
        if (noun.length() >= 2) {
            word = word.replaceFirst("^" + Pattern.quote(noun) + "的?", "");
        }
        if (ds.name().length() >= 4) {
            word =
                    word.replaceFirst(
                            "^" + Pattern.quote(ds.name().substring(ds.name().length() - 2)) + "的",
                            "");
        }
        var select = selection(word, true);
        if (select != null) {
            return subset(count, select);
        }
        // 损耗必须有唯一的总量依据，且两个重量指标都是同源、同单位、未加过滤的求和。
        if (!word.equals("损耗")) {
            return null;
        }
        var loss = measure(word + "重量");
        if (loss == null || !plainSum(loss) || loss.unit().isBlank()) {
            return null;
        }
        var totals =
                metrics.stream()
                        .filter(m ->
                                !m.equals(loss)
                                        && m.unit().equals(loss.unit())
                                        && plainSum(m)
                                        && m.name().endsWith("重量")
                                        && ds.name().endsWith(m.name().replaceFirst("重量$", "")))
                        .toList();
        return totals.size() == 1 ? division(loss, totals.getFirst()) : null;
    }

    private boolean plainSum(Metric m) {
        var c = model.caliber(m.defaultCaliber()).orElseThrow();
        var aggregate = c.aggregation();
        return aggregate != null && aggregate.fn() == AggFunction.SUM && c.filters().isEmpty();
    }

    private String source(String term) {
        String trimmed = term.replaceFirst("的$", "");
        if (count == null) {
            return trimmed;
        }
        String noun = count.name().replaceFirst("(?:记录数|数量|数)$", "");
        for (String name : List.of(ds.name(), noun, noun.replaceFirst("通话", "电话"))) {
            if (name.length() >= 2) {
                trimmed = trimmed.replaceFirst("的?" + Pattern.quote(name) + "$", "");
            }
        }
        return trimmed.replaceFirst("的$", "");
    }

    private @Nullable Selection explicitValue(String input) {
        var expression = Pattern.compile("^(.{1,32}?)(?:等于|为|是|=)(.+)$").matcher(input);
        if (!expression.matches()) {
            return null;
        }
        String key = expression.group(1);
        var choices =
                dimensions.stream()
                        .filter(d -> d.name().equals(key) || d.synonyms().contains(key))
                        .toList();
        if (choices.size() != 1) {
            return null;
        }
        var dimension = choices.getFirst();
        var value = expression.group(2);
        var matches = queries.values(dimension.key(), ds, model, scope, List.of(value));
        if (matches.isEmpty()
                || !matches.get().complete()
                || !matches.get().values().equals(List.of(value))) {
            return null;
        }
        return new Selection(dimension, value);
    }

    private @Nullable Selection selection(String input, boolean state) {
        if (input.isBlank()) {
            return null;
        }
        List<Selection> found = new ArrayList<>();
        if (input.matches(".+(?:等于|为|是|=).+")) {
            return explicitValue(input);
        }
        for (var dim : dimensions) {
            String label = dim.name();
            String term = input;
            if (state && !label.endsWith("状态") && !label.startsWith("是否")) {
                continue;
            }
            if (label.startsWith("是否") && label.substring(2).equals(input)) {
                term = "是";
            }
            if (label.endsWith("行业")) {
                term = term.replaceFirst("行业$", "");
            }
            if (label.endsWith("等级")) {
                term = term.replaceFirst("果$", "");
            }
            if (label.startsWith("客户")) {
                term = term.replaceFirst("客户$", "");
            }
            if (term.isBlank()) {
                continue;
            }
            var wanted = state ? List.of(term, "已" + term) : List.of(term);
            var matches = queries.values(dim.key(), ds, model, scope, wanted);
            if (matches.isEmpty() || !matches.get().complete()) {
                continue;
            }
            for (String value : matches.get().values()) {
                if (wanted.contains(value)) {
                    found.add(new Selection(dim, value));
                }
            }
        }
        return found.size() == 1 ? found.getFirst() : null;
    }

    private @Nullable Plan average(String text) {
        if (count == null) {
            return null;
        }
        var tables =
                RecordTable.of(model, scope).stream()
                        .filter(t ->
                                t.dataset().key().equals(ds.key()) && t.count().equals(count.key()))
                        .toList();
        if (tables.size() != 1) {
            return null;
        }
        var plans = new ArrayList<Plan>();
        for (var field : tables.getFirst().measures()) {
            var prefix = prefix(text, field);
            if (prefix == null) {
                continue;
            }
            String term =
                    source(prefix)
                            .replaceFirst(
                                    "给" + Pattern.quote(ds.name().replaceFirst("通话$", "")) + "打$",
                                    "");
            // 记录名之前的签订动作只适用于合同，业务限定必须是数据集名称的后缀。
            if (count.name().endsWith("合同数")
                    && term.matches("(?:签|签订|签署)的.{2,}")
                    && ds.name().endsWith(term.substring(term.indexOf("的") + 1))) {
                term = "";
            }

            var select = term.isEmpty() ? null : selection(term, false);
            if (!term.isEmpty() && select == null) {
                continue;
            }
            var projection = new Projection("average", field.field(), null);
            plans.add(
                    new Plan(
                            count,
                            projection,
                            null,
                            select,
                            "平均" + field.names().getFirst() + "（忽略空值，保留零值）"));
        }
        return plans.size() == 1 ? plans.getFirst() : null;
    }

    private static @Nullable String prefix(String text, RecordTable.Measure f) {
        for (String name : f.names()) {
            var alternatives = new ArrayList<String>();
            alternatives.add(name);
            if (f.unit().equals("秒") || f.unit().equals("分钟")) {
                alternatives.add(name + "时间");
            }
            if (f.unit().equals("天") && name.endsWith("期")) {
                alternatives.add(name.substring(0, name.length() - 1));
            }
            for (String alias : alternatives) {
                String end =
                        f.unit().isBlank() ? "" : "(?:(?:多少|几)" + Pattern.quote(f.unit()) + ")?";
                var m =
                        Pattern.compile(
                                        "(?:平均"
                                                + Pattern.quote(alias)
                                                + "|"
                                                + Pattern.quote(alias)
                                                + "平均)"
                                                + end
                                                + "$")
                                .matcher(text);
                if (m.find()) {
                    return text.substring(0, m.start());
                }
            }
        }
        return null;
    }
}
