package io.staffos.agent.nlq;

import io.staffos.common.Scope;
import io.staffos.language.Vocabulary;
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
    private static final Vocabulary LEXICON = Vocabulary.of("spoken");
    private static final Vocabulary REQUESTS = Vocabulary.of("requirements");

    record Selection(Dimension dimension, String value) {}

    record Plan(
            Metric base,
            @Nullable Projection projection,
            @Nullable Metric denominator,
            @Nullable Selection filter,
            String label) {}

    ParseOutcome.@Nullable Understood read(String text, Dates dates) {
        var pricing = new SpokenPricing(this).read(text, dates);
        if (pricing != null) {
            return pricing;
        }
        var expression = new SpokenArithmetic(this).declared(text, dates);
        if (expression != null) {
            return expression;
        }
        var compound = new SpokenClauses(this).read(text, dates);
        if (compound != null || SpokenClauses.paired(text)) {
            return compound;
        }
        var conversion = Pattern.compile("^(?:把|将)?(.+?)的(.+?(?:换算|折算|折合).+)$").matcher(text);
        if (conversion.matches()) {
            var condition = qualified(conversion.group(1));
            var request =
                    new MeasureRequest(ds, model, scope, queries, metrics)
                            .read(conversion.group(2), dates, count);
            if (condition != null
                    && request != null
                    && request.query().derived().stream()
                            .anyMatch(d -> d.name().startsWith("converted_"))) {
                return applyConditions(request, Map.of(condition.dimension().key(), condition));
            }
        }
        if (text.matches(".*占(?:当月|该月)(?:全部|所有).*")
                && (dates.start().getDayOfMonth() != 1
                        || !dates.end().equals(dates.start().plusMonths(1).minusDays(1)))) {
            return null;
        }
        if (count != null && text.matches(".*(?:或|以外|之外).*")) {
            var selected =
                    new SpokenRecordSet(
                                    new SpokenValues(ds, model, scope, queries, dimensions),
                                    metrics,
                                    count)
                            .read(text, dates);
            if (selected != null) {
                return selected;
            }
        }
        var measured =
                new MeasureRequest(ds, model, scope, queries, metrics).read(text, dates, count);
        if (measured != null) {
            return measured;
        }
        return aggregate(text, dates);
    }

    private ParseOutcome.@Nullable Understood aggregate(String text, Dates dates) {
        if (!text.matches(LEXICON.expand(".*(?:{{calculation.operator}}).*"))) {
            return null;
        }
        if (text.matches(".*(?:均值|平均).*")) {
            text =
                    text.replaceFirst("[，,](?:忽略|不计入?|跳过|排除)(?:空白|空值|缺失值)(?:记录|项)?$", "")
                            .replaceFirst("[，,]不(?:把|将)(?:空白|空值|缺失值)(?:当作|视为|计为|算作)(?:零|0)$", "");
        }
        var excluded = Pattern.compile("^(?:不含|排除|未采用|不采用)(.{1,24}?)的?[，,]?(平均.+)$").matcher(text);
        if (excluded.matches()) {
            var value = qualified(excluded.group(1));
            String requested = excluded.group(2).replaceFirst("(?:是多少|多少)$", "");
            var plan = publishedAverage(requested);
            if (value == null || plan == null || plan.filter() != null) {
                return null;
            }
            return applyConditions(
                    query(plan, dates, List.of(), false, false),
                    Map.of(value.dimension().key(), value),
                    true);
        }
        var grouped = SpokenRatioScope.read(text, dates, this);
        if (grouped != null) {
            return grouped;
        }
        var scoped = scopedCount(text, dates);
        if (scoped != null) {
            return scoped;
        }
        var within = withinGroup(text, dates);
        if (within != null) {
            return within;
        }
        if (text.matches(".*减去.+[，,]再除以.+")) {
            return calculation(text, dates);
        }
        int delimiter = Math.max(text.indexOf('，'), text.indexOf(','));
        if (delimiter > 0 && text.substring(0, delimiter).matches(".+(?:为|等于|是|=).+")) {
            return restricted(text, dates);
        }
        return calculation(text, dates);
    }

    /** “只看某类记录，另一类占该范围全部记录”要求分母指回已核实的共同维度。 */
    private ParseOutcome.@Nullable Understood scopedCount(String text, Dates dates) {
        if (count == null || count.name().length() < 3) {
            return null;
        }
        String noun = Pattern.quote(count.name().replaceFirst("(?:数量|数)$", ""));
        var match =
                Pattern.compile(
                                "^(?:只考虑|只看|限定)的?(.{1,22}?)的?"
                                        + noun
                                        + "[，,](.{1,22}?)的?"
                                        + noun
                                        + "占该(.{1,16}?)(?:全部|所有)"
                                        + noun
                                        + "的?(?:百分比|比例|比重)$")
                        .matcher(text);
        if (!match.matches()) {
            return null;
        }
        var common = qualified(match.group(1));
        var part = qualified(match.group(2));
        if (common == null
                || part == null
                || common.dimension().equals(part.dimension())
                || !common.dimension().name().equals(match.group(3))) {
            return null;
        }
        var plan = subset(count, part);
        return query(
                new Plan(count, plan.projection(), count, common, plan.label()),
                dates,
                List.of(),
                false,
                false);
    }

    /** “某范围的度量中，一类记录占多少”。范围同时限定两边，类别只影响分子。 */
    private ParseOutcome.@Nullable Understood withinGroup(String text, Dates dates) {
        var parts =
                Pattern.compile(
                                LEXICON.expand(
                                        "^(.+?)(?:里|之?中)[，,]?(.+?)(?:占了?|的占比是?)(?:{{calculation.share}})$"))
                        .matcher(text);
        if (!parts.matches()) {
            return null;
        }
        var matches = new ArrayList<Plan>();
        var by = Pattern.compile("^(?:各|每)(?:个|种|家)?(.+?)(?:各自|自己)的(.+)$").matcher(parts.group(1));
        if (by.matches()) {
            return groupedPart(by, parts.group(2), dates);
        }
        for (var metric : metrics) {
            if (!summable(metric)) {
                continue;
            }
            var names = new ArrayList<>(metric.synonyms());
            names.add(metric.name());
            for (String label : names.stream().distinct().filter(n -> n.length() >= 2).toList()) {
                if (!parts.group(1).endsWith(label)) {
                    continue;
                }
                String prefix =
                        parts.group(1)
                                .substring(0, parts.group(1).length() - label.length())
                                .replaceFirst("的$", "");
                var common = qualified(prefix);
                var numerator = qualified(parts.group(2));
                if (common == null
                        || numerator == null
                        || common.dimension().key().equals(numerator.dimension().key())) {
                    continue;
                }
                var plan = subset(metric, numerator);
                matches.add(new Plan(plan.base(), plan.projection(), metric, common, plan.label()));
            }
        }
        return matches.size() == 1
                ? query(matches.getFirst(), dates, List.of(), false, false)
                : null;
    }

    private ParseOutcome.@Nullable Understood groupedPart(
            java.util.regex.Matcher by, String input, Dates dates) {

        var dims =
                dimensions.stream()
                        .filter(d ->
                                d.name().equals(by.group(1)) || d.synonyms().contains(by.group(1)))
                        .toList();
        var part = qualified(input);
        var metric = measure(by.group(2));
        if (dims.size() != 1
                || part == null
                || metric == null
                || !summable(metric)
                || dims.getFirst().equals(part.dimension())) {
            return null;
        }
        return query(subset(metric, part), dates, List.of(dims.getFirst().key()), false, false);
    }

    private ParseOutcome.@Nullable Understood calculation(String text, Dates dates) {
        String body =
                text.replaceFirst("(?:是多少|多少|怎么样)$", "")
                        .replaceFirst("(?:的)?(?:平均值|均值)$", "平均")
                        .replaceFirst("^" + Pattern.quote(ds.name()) + "的?", "");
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
        if (!top && !rank && body.matches(".*(?:加上|减去|乘以).*")) {
            return new SpokenArithmetic(this).read(body, dates, groups);
        }
        String[] requests = body.split("(?:以及|和|及|、|，)", -1);
        if (requests.length == 2
                && body.contains("平均")
                && !top
                && !rank
                && !body.matches(".*(?:占|除以).*")) {
            return combined(requests, dates, groups);
        }
        var plan = plan(body);
        if (plan == null) {
            return null;
        }
        return query(plan, dates, groups, top, rank);
    }

    /** 逗号前的显式条件属于整个计算。分子内部的限定保留在原投影中。 */
    private ParseOutcome.@Nullable Understood restricted(String text, Dates dates) {
        String[] parts = text.split("[，,]", -1);
        if (parts.length < 2 || parts.length > 5) {
            return null;
        }
        var conditions = new java.util.LinkedHashMap<String, Selection>();
        for (int i = 0; i < parts.length - 1; i++) {
            for (String term : parts[i].split("并且|且", -1)) {
                String requested = term.replaceFirst("^(?:限定|只看|筛选)", "");
                var selection = explicitValue(requested);
                if (selection == null && count != null) {
                    var noun = count.name().replaceFirst("(?:数量|数)$", "");
                    if (noun.length() >= 2 && requested.endsWith("的" + noun)) {
                        selection =
                                explicitValue(
                                        requested.substring(
                                                0, requested.length() - noun.length() - 1));
                    }
                }
                if (selection == null
                        || conditions.put(selection.dimension().key(), selection) != null) {
                    return null;
                }
            }
        }
        var parsed = read(parts[parts.length - 1], dates);
        if (parsed == null) {
            return null;
        }
        return applyConditions(parsed, conditions);
    }

    private ParseOutcome.@Nullable Understood applyConditions(
            ParseOutcome.Understood parsed, Map<String, Selection> conditions) {
        return applyConditions(parsed, conditions, false);
    }

    private ParseOutcome.@Nullable Understood applyConditions(
            ParseOutcome.Understood parsed, Map<String, Selection> conditions, boolean exclude) {
        var q = parsed.query();
        var filters = new ArrayList<io.staffos.query.protocol.FilterNode>();
        var existing = q.filters();
        if (existing != null) {
            if (existing.leaves().stream().anyMatch(f -> conditions.containsKey(f.field()))) {
                return null;
            }
            filters.add(existing);
        }
        var hints = new ArrayList<>(parsed.frame().understood());
        for (var part : conditions.values()) {
            filters.add(
                    io.staffos.query.protocol.FilterNode.leaf(
                            part.dimension().key(), exclude ? "ne" : "eq", part.value()));
            hints.add("共同条件：" + part.dimension().name() + (exclude ? "不为" : "为") + part.value());
        }
        var next =
                new SemanticQuery(
                        q.version(),
                        q.dataset(),
                        q.metrics(),
                        q.derived(),
                        q.dimensions(),
                        filters.size() == 1
                                ? filters.getFirst()
                                : io.staffos.query.protocol.FilterNode.and(filters),
                        q.having(),
                        q.time(),
                        q.orderBy(),
                        q.limit(),
                        q.options());
        queries.compile(next, model, scope);
        return new ParseOutcome.Understood(next, QuestionFrame.fromQuery(next, hints), "rule");
    }

    boolean summable(Metric m) {
        var c = model.caliber(m.defaultCaliber()).orElseThrow();
        var aggregate = c.aggregation();
        return aggregate != null
                && aggregate.fn() == AggFunction.SUM
                && c.additivity() == io.staffos.semantic.model.Enums.Additivity.ADDITIVE
                && !m.unit().isBlank()
                && m.key().matches("[\\p{L}_][\\p{L}\\p{N}_]*");
    }

    private String group(String body, boolean top, List<String> groups) {
        for (var dim : dimensions) {
            var names = RecordLanguage.dimensionNames(dim, dimensions);
            if (names.isEmpty()) {
                continue;
            }
            var name = RecordLanguage.literal(names);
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
        return new ParseOutcome.Understood(
                combined, QuestionFrame.fromQuery(combined, hints), "rule");
    }

    ParseOutcome.Understood query(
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
        // 排序和派生列在构造基础帧之后才确定，追问必须从最终查询还原。
        return new ParseOutcome.Understood(query, QuestionFrame.fromQuery(query, hints), "rule");
    }

    private @Nullable Plan plan(String text) {
        if (text.contains("平均")) {
            return average(text);
        }
        if (text.endsWith("率") && !text.contains("占")) {
            return rate(text.substring(0, text.length() - 1));
        }
        return portion(AggregateRequest.proportion(text));
    }

    private @Nullable Plan portion(String expression) {
        var parts = expression.split("占|除以", -1);
        if (parts.length != 2) {
            return null;
        }
        String right = parts[1].replaceFirst("的?(?:百分比|比例|多少|比重|几成)$", "").replaceFirst("的$", "");
        if (expression.contains("占") && REQUESTS.is("ratio.all", right)) {
            return partOfAll(parts[0]);
        }
        var denominator = measure(right);
        if (denominator == null && expression.contains("占")) {
            right = right.replaceFirst("^(?:(?:当月|该月)?(?:全部|所有)|总共|总)(?:的)?", "");
            denominator = measure(right);
        }
        if (denominator == null && right.endsWith("总量")) {
            denominator = measure(right.substring(0, right.length() - 2));
        }
        var numerator = measure(parts[0]);
        if (numerator != null) {
            if (denominator == null
                    || expression.contains("占") && !numerator.unit().equals(denominator.unit())) {
                return null;
            }
            return division(numerator, denominator);
        }
        if (!expression.contains("占")) {
            return null;
        }
        if (denominator == null) {
            return scopedTotal(parts[0], right);
        }
        // 同义别名无法决定分母范围。两侧都回到已绑定的指标身份再截取分子条件。
        String prefix = AggregateRequest.numeratorPrefix(this, parts[0], right, denominator);
        if (prefix.equals(parts[0]) && !right.endsWith("总量")) {
            if (denominator != count
                    || right.length() < 2
                    || !prefix.endsWith(right.substring(right.length() - 1) + "子")) {
                return null;
            }
            prefix = prefix.substring(0, prefix.length() - 2).replaceFirst("的$", "");
        }
        var select = qualified(prefix);
        return select == null ? null : subset(denominator, select);
    }

    /** 「转账的回收单占全部的比例」没有重复度量，分母就是去掉条件后的同一个度量。 */
    private @Nullable Plan partOfAll(String above) {
        Metric base = null;
        String prefix = "";
        for (int at = 1; at < above.length() && base == null; at++) {
            base = measure(above.substring(at));
            prefix = above.substring(0, at).replaceFirst("的$", "");
        }
        var select = base == null || !plainSum(base) && base != count ? null : qualified(prefix);
        return select == null ? null : subset(base, select);
    }

    /** 全部某维度的某个量，省略的度量前缀必须可以从分子唯一还原。 */
    private @Nullable Plan scopedTotal(String above, String below) {
        var plans = new ArrayList<Plan>();
        for (var d : dimensions) {
            if (!below.startsWith(d.name())) {
                continue;
            }
            String suffix = below.substring(d.name().length()).replaceFirst("^的", "");
            if (suffix.length() < 2) {
                continue;
            }
            for (var m : metrics) {
                if (!m.name().endsWith(suffix) || !above.endsWith(m.name()) || !plainSum(m)) {
                    continue;
                }
                var prefix =
                        above.substring(0, above.length() - m.name().length())
                                .replaceFirst("的$", "");
                var part = qualified(prefix);
                if (part != null && part.dimension().key().equals(d.key())) {
                    plans.add(subset(m, part));
                }
            }
        }
        return plans.size() == 1 ? plans.getFirst() : null;
    }

    private @Nullable Selection qualified(String prefix) {
        var direct = selection(prefix, false);
        if (direct != null || prefix.matches(".*(?:=|等于|为|是).*")) {
            return direct;
        }
        var parts = new ArrayList<Selection>();
        for (var dim : dimensions) {
            if (prefix.endsWith(dim.name()) && prefix.length() > dim.name().length()) {
                var part =
                        explicitValue(
                                dim.name()
                                        + "="
                                        + prefix.substring(
                                                0, prefix.length() - dim.name().length()));
                if (part != null) {
                    parts.add(part);
                }
            }
        }
        return parts.size() == 1 ? parts.getFirst() : null;
    }

    @Nullable Metric measure(String name) {
        var matches =
                metrics.stream()
                        .filter(m ->
                                m.name().equals(name)
                                        || m.synonyms().contains(name)
                                        || m.name().matches(".+(?:重量|数量|件数|里程|册数)")
                                                && m.name()
                                                        .replaceFirst("(?:重量|数量|件数|里程|册数)$", "总量")
                                                        .equals(name)
                                        || m == count && RecordLanguage.recordName(m, name))
                        .toList();
        return matches.size() == 1 ? matches.getFirst() : null;
    }

    private @Nullable Plan division(Metric above, Metric below) {
        return division(above, below, null);
    }

    @Nullable Plan division(Metric above, Metric below, @Nullable Selection filter) {
        if (above.equals(below)) {
            return null;
        }
        var published = Ratio.equivalent(above.key(), below.key(), model, scope);
        if (published.isPresent()) {
            var metric = published.get();
            return new Plan(metric, null, null, filter, metric.name());
        }
        return new Plan(above, null, below, filter, above.name() + " ÷ " + below.name());
    }

    static Plan subset(Metric base, Selection part) {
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

    private @Nullable Plan rate(String definition) {
        if (count == null || definition.length() < 2) {
            return null;
        }
        String word = source(definition);
        for (String noun : RecordLanguage.nouns(count)) {
            if (word.startsWith(noun)) {
                word = word.substring(noun.length()).replaceFirst("^的", "");
                break;
            }
        }
        var select = selection(word, true);
        if (select != null) {
            return subset(count, select);
        }
        // 仅同量纲部分与明确以来源命名的总量可以组成隐含比率，双侧均需唯一、可加并且不带过滤。
        if (!RecordLanguage.WORDS.is("ratio.component", word)) {
            return null;
        }
        String label = word;
        var sums = metrics.stream().filter(this::plainSum).filter(this::summable).toList();
        var partial =
                sums.stream()
                        .filter(m -> RecordLanguage.quantityStem(m.name()).equals(label))
                        .toList();
        if (partial.size() != 1) {
            return null;
        }
        var part = partial.getFirst();
        var totals =
                sums.stream()
                        .filter(m -> !m.equals(part) && m.unit().equals(part.unit()))
                        .filter(m -> {
                            String stem = RecordLanguage.quantityStem(m.name());
                            return stem.length() >= 2
                                    && !stem.equals(m.name())
                                    && RecordLanguage.base(ds.name()).endsWith(stem);
                        })
                        .toList();
        return totals.size() == 1 ? division(part, totals.getFirst()) : null;
    }

    boolean plainSum(Metric m) {
        var c = model.caliber(m.defaultCaliber()).orElseThrow();
        var aggregate = c.aggregation();
        return aggregate != null && aggregate.fn() == AggFunction.SUM && c.filters().isEmpty();
    }

    private String source(String term) {
        String trimmed = term.replaceFirst("的$", "");
        if (count == null) {
            return trimmed;
        }
        var labels = new ArrayList<>(RecordLanguage.nouns(count));
        labels.add(ds.name());
        for (String name :
                labels.stream()
                        .sorted(java.util.Comparator.comparingInt(String::length).reversed())
                        .toList()) {
            if (name.length() >= 2 && trimmed.endsWith(name)) {
                trimmed = trimmed.substring(0, trimmed.length() - name.length());
                break;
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
            if (term.isBlank()) {
                continue;
            }
            var options = new java.util.LinkedHashSet<String>();
            options.add(term);
            if (state) {
                options.add("已" + term);
            }
            for (var suffix : RecordLanguage.qualifiers(dim)) {
                if (term.endsWith(suffix) && term.length() > suffix.length()) {
                    options.add(term.substring(0, term.length() - suffix.length()));
                }
            }
            if (!state) {
                options.addAll(RecordLanguage.carried(options));
            }
            var wanted = options.stream().map(dim::normalize).distinct().toList();
            var matches = queries.values(dim.key(), ds, model, scope, wanted);
            if (matches.isEmpty() || !matches.get().complete()) {
                return null;
            }
            for (String value : matches.get().values()) {
                if (wanted.contains(value)) {
                    found.add(new Selection(dim, value));
                }
            }
        }
        return found.size() == 1 ? found.getFirst() : null;
    }

    private @Nullable Plan publishedAverage(String text) {
        var exact =
                metrics.stream()
                        .filter(m -> m.name().equals(text) || m.synonyms().contains(text))
                        .toList();
        if (exact.isEmpty()) {
            return average(text);
        }
        if (exact.size() != 1) {
            return null;
        }
        var metric = exact.getFirst();
        var caliber = model.caliber(metric.defaultCaliber()).orElseThrow();
        var aggregation = caliber.aggregation();
        return aggregation != null
                        && aggregation.fn() == AggFunction.AVG
                        && caliber.filters().isEmpty()
                ? new Plan(metric, null, null, null, metric.name())
                : null;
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
        var table = tables.getFirst();
        String normalized = AverageWords.perRecord(text, table, count);
        var plans = new ArrayList<Plan>();
        for (var field : tables.getFirst().measures()) {
            var prefix = AverageWords.prefix(normalized, field);
            if (prefix == null) {
                continue;
            }
            String term = RecordLanguage.averageSubject(ds, count, source(prefix), prefix, table);
            var select = term.isEmpty() ? null : qualified(term);
            if (!term.isEmpty() && select == null) {
                continue;
            }
            var published = averages(field, count);
            if (published.size() > 1) {
                return null;
            }
            var projection =
                    published.isEmpty() ? new Projection("average", field.field(), null) : null;
            plans.add(
                    new Plan(
                            published.isEmpty() ? count : published.getFirst(),
                            projection,
                            null,
                            select,
                            "平均" + field.names().getFirst() + "（忽略空值，保留零值）"));
        }
        return plans.size() == 1 ? plans.getFirst() : null;
    }

    private List<Metric> averages(RecordTable.Measure field, Metric records) {
        return metrics.stream()
                .filter(m -> {
                    var c = model.caliber(m.defaultCaliber()).orElseThrow();
                    var a = c.aggregation();
                    return a != null
                            && a.fn() == AggFunction.AVG
                            && c.filters().isEmpty()
                            && a.field().equals(field.field())
                            && java.util.Objects.equals(
                                    c.timeField(),
                                    model.caliber(records.defaultCaliber())
                                            .orElseThrow()
                                            .timeField());
                })
                .toList();
    }
}
