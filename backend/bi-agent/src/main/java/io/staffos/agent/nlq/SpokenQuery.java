package io.staffos.agent.nlq;

import io.staffos.common.BiException;
import io.staffos.common.Scope;
import io.staffos.query.QueryService;
import io.staffos.semantic.model.Dataset;
import io.staffos.semantic.model.Dimension;
import io.staffos.semantic.model.Enums.AggFunction;
import io.staffos.semantic.model.Metric;
import io.staffos.semantic.model.SemanticModel;
import io.staffos.semantic.service.SemanticSearch;
import java.math.BigDecimal;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/** 目录驱动的口语补充。只接受完整匹配的首问，所有字段、指标和取值必须来自同一份授权数据。 */
public final class SpokenQuery {
    private static final Pattern CALL_TOTAL =
            Pattern.compile("(?:接了?|接听了?)?(?:几|多少)通电话[，,](?:一共|总共|合计)?(?:多少|几)分钟$");
    private static final Pattern DATE =
            Pattern.compile(
                    "上上周|上周末(?:两天)?|上周|上个?月|昨天|(?<![0-9年])([1-9]|1[0-2])月份?(?:头([1-9]|[12][0-9]|3[01])天)?");
    private final Dataset ds;
    private final SemanticModel model;
    private final Scope scope;
    private final QueryService queries;
    private final List<Metric> metrics;
    private final List<Dimension> dimensions;
    private final Map<String, List<String>> filters = new LinkedHashMap<>();
    private final List<String> groups = new ArrayList<>();
    private final List<Extra.RowLimit> rows = new ArrayList<>();
    private String rest;
    private boolean lowest;
    private boolean first;
    private boolean daily;
    private boolean ranking;
    private boolean separate;
    private boolean detail;
    private boolean single;
    private final List<Threshold> thresholds = new ArrayList<>();
    private final Map<String, List<String>> excluded = new LinkedHashMap<>();
    private @Nullable String calc;
    private @Nullable String grain;
    private @Nullable String comparison;

    private SpokenQuery(
            String text, SemanticModel model, Dataset ds, Scope scope, QueryService queries) {
        this.rest = text;
        this.ds = ds;
        this.model = model;
        this.scope = scope;
        this.queries = queries;
        metrics =
                model.metrics().stream()
                        .filter(m ->
                                model.datasetsOf(m.key()).equals(List.of(ds.key()))
                                        && SemanticSearch.queryable(model, m, scope))
                        .toList();
        dimensions =
                ds.fields().stream()
                        .filter(f -> f.sensitivity() <= scope.clearance())
                        .map(Dataset.DatasetField::dimension)
                        .filter(Objects::nonNull)
                        .distinct()
                        .map(model::dimension)
                        .flatMap(java.util.Optional::stream)
                        .filter(d -> SemanticSearch.visible(model, d.domain(), scope))
                        .sorted(
                                Comparator.comparingInt((Dimension d) -> d.name().length())
                                        .reversed())
                        .toList();
    }

    public static ParseOutcome.@Nullable Understood read(
            String text, SemanticModel model, Dataset ds, Scope scope, QueryService queries) {
        if (text.length() <= 100
                && (text.startsWith("目前") || text.startsWith("所有"))
                && SemanticSearch.visible(model, ds.domain(), scope)) {
            return RecordStatus.read(text, model, ds, scope, queries);
        }
        if (text.length() > 100
                || !DATE.matcher(text).find()
                || !SemanticSearch.visible(model, ds.domain(), scope)) {
            return null;
        }
        try {
            var reader =
                    new SpokenQuery(
                            text.strip().replaceFirst("[?？]$", ""), model, ds, scope, queries);
            if (text.matches(".*(?:平均|占|除以|率).*")) {
                String original = reader.rest;
                var period = reader.period();
                if (period != null) {
                    var counts = reader.metrics.stream().filter(reader::recordCount).toList();
                    var answer =
                            new SpokenCalculations(
                                            ds,
                                            model,
                                            scope,
                                            queries,
                                            reader.metrics,
                                            reader.dimensions,
                                            counts.size() == 1 ? counts.getFirst() : null)
                                    .read(reader.rest, period);
                    if (answer != null) {
                        return answer;
                    }
                }
                reader.rest = original;
            }
            var frame = reader.parse();
            if (frame == null) {
                return null;
            }
            var query = frame.toQuery();
            if (reader.ranking) {
                query =
                        new io.staffos.query.protocol.SemanticQuery(
                                query.version(),
                                query.dataset(),
                                query.metrics(),
                                query.derived(),
                                query.dimensions(),
                                query.filters(),
                                query.having(),
                                query.time(),
                                List.of(
                                        new io.staffos.query.protocol.SemanticQuery.OrderBy(
                                                frame.metrics().getFirst(), true)),
                                null,
                                query.options());
            }
            queries.compile(query, model, scope);
            return new ParseOutcome.Understood(
                    query, frame.withUnderstood(FrameText.understood(frame, model)), "rule");
        } catch (BiException rejected) {
            return null;
        }
    }

    private @Nullable Dates period() {
        var time = DATE.matcher(rest);
        if (!time.find()) {
            return null;
        }
        LocalDate now = queries.today();
        String phrase = time.group();
        LocalDate monday =
                now.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY)).minusWeeks(1);
        rest = time.replaceFirst("");
        if (phrase.startsWith("上周末")) {
            return new Dates(monday.plusDays(5), monday.plusDays(6));
        }
        if ("上上周".equals(phrase)) {
            monday = monday.minusWeeks(1);
        }
        if (phrase.endsWith("周")) {
            return new Dates(monday, monday.plusDays(6));
        }
        if ("昨天".equals(phrase)) {
            return new Dates(now.minusDays(1), now.minusDays(1));
        }
        YearMonth month = YearMonth.from(now).minusMonths(1);
        if (time.group(1) != null) {
            int m = Integer.parseInt(time.group(1));
            month = YearMonth.of(now.getYear(), m);
            if (month.isAfter(YearMonth.from(now))) {
                return null;
            }
        }
        int last = time.group(2) == null ? month.lengthOfMonth() : Integer.parseInt(time.group(2));
        if (last > month.lengthOfMonth()) {
            return null;
        }
        return new Dates(month.atDay(1), month.atDay(last));
    }

    private @Nullable QuestionFrame parse() {
        if (metrics.isEmpty()) {
            return null;
        }
        Dates dates = consecutiveMonths();
        if (dates == null) {
            dates = period();
        }
        if (dates == null || !pairedMonth(dates)) {
            return null;
        }
        structure();
        // 统计笔数和金额是两个请求，不能把第一个指标的名词当成数据来源略掉。
        if (rest.matches(".*(?:有多少|有几|多少)[^，,]{1,16}[，,].*(?:多少|几).*")
                && !CALL_TOTAL.matcher(rest).find()) {
            return null;
        }
        if (first && daily) {
            return null;
        }
        for (var d : dimensions) {
            group(d);
        }
        var counts = metrics.stream().filter(this::recordCount).toList();
        var count = counts.size() == 1 ? counts.getFirst() : null;
        if (count != null) {
            rest = new SpokenRowLimits(ds, scope, model, metrics).consume(rest, rows);
        }
        if (groups.size() == 1
                && rest.matches(".*电话，?各?有多少$")
                && count != null
                && count.name().contains("通话")) {
            rest = rest.replaceFirst("电话，?各?有多少$", "电话有多少通");
        }
        var chosen = choose(count);
        region(chosen);
        if (chosen.isEmpty() || !residual() || !valid(chosen)) {
            return null;
        }
        return result(chosen, dates);
    }

    private void region(List<Metric> chosen) {
        if (rest.contains("全国")
                && chosen.size() == 1
                && groups.isEmpty()
                && RecordStatus.nationwide(model, scope, queries, ds, chosen.getFirst())) {
            take("全国");
        }
    }

    private @Nullable QuestionFrame result(List<Metric> chosen, Dates dates) {
        var keys = chosen.stream().map(Metric::key).toList();
        Extra.Detail listing = null;
        if (detail || single) {
            var tables =
                    RecordTable.of(model, scope).stream()
                            .filter(t -> t.dataset().key().equals(ds.key()))
                            .toList();
            if (tables.size() != 1) {
                return null;
            }
            listing = tables.getFirst().detail(keys, model, scope);
            if (listing == null) {
                return null;
            }
        }
        return new QuestionFrame(
                keys,
                groups,
                filters,
                excluded,
                thresholds,
                dates,
                null,
                null,
                grain,
                comparison,
                calc,
                first ? 1 : null,
                lowest,
                null,
                List.of(),
                new Extra(false, rows, null, listing, null, null));
    }

    private void structure() {
        daily = take("每天");
        if (daily) {
            grain = "day";
        }
        separate =
                rest.contains("各有多少")
                        || rest.contains("分别")
                        || rest.contains("哪个更高")
                        || rest.contains("各打来")
                        || rest.contains("各签了");
        first = take("哪个更高") || take("最多") || take("最高") || take("最低") || take("最少");
    }

    private @Nullable Dates consecutiveMonths() {
        var pair = Pattern.compile("^([1-9]|1[0-2])月(?:和|与)([1-9]|1[0-2])月").matcher(rest);
        if (!pair.find() || !rest.contains("分别")) {
            return null;
        }
        int one = Integer.parseInt(pair.group(1));
        int two = Integer.parseInt(pair.group(2));
        if (one + 1 != two || two > queries.today().getMonthValue()) {
            return null;
        }
        rest = pair.replaceFirst("").replaceFirst("分别", "");
        grain = "month";
        return new Dates(
                LocalDate.of(queries.today().getYear(), one, 1),
                YearMonth.of(queries.today().getYear(), two).atEndOfMonth());
    }

    private boolean valid(List<Metric> chosen) {
        if (first && !single && groups.size() != 1) {
            return false;
        }
        if ((single || detail)
                && (!groups.isEmpty() || daily || comparison != null || calc != null)) {
            return false;
        }
        if (!rows.isEmpty()
                && !recordCount(chosen.getFirst())
                && !rest.isBlank()
                && !rest.equals("一共多少")) {
            return false;
        }
        if (groups.size() != groups.stream().distinct().count()) {
            return false;
        }
        if (daily && comparison != null) {
            return false;
        }
        return !QuestionFrame.SHARE.equals(calc) || groups.size() == 1;
    }

    /** 只合并相邻的两个明确月份。比较与逐月列出分别保留自己的日期语义。 */
    private boolean pairedMonth(Dates dates) {
        if (!DATE.matcher(rest).find()) {
            return true;
        }
        if (dates.start().getDayOfMonth() != 1
                || dates.end().getDayOfMonth() != dates.end().lengthOfMonth()) {
            return false;
        }
        int prior = dates.start().minusMonths(1).getMonthValue();
        var compare = Pattern.compile("(?:跟|比|与)" + prior + "月(?:比怎么样|多还是少|相比)").matcher(rest);
        if (!compare.find()) {
            return false;
        }
        comparison = "mom";
        rest = compare.replaceFirst("");
        return !DATE.matcher(rest).find();
    }

    private void normalize(@Nullable Metric count) {
        if (rest.contains("退单的") && dimensions.stream().anyMatch(d -> d.name().equals("订单状态"))) {
            rest = rest.replaceFirst("^退单的", "已退单的").replaceFirst("一共涉及多少", "合计");
        }
        if (count != null && count.name().endsWith("合同数")) {
            rest = rest.replaceFirst("租出去的", "").replaceFirst("各签了", "签了");
        }
        if (!groups.isEmpty()) {
            rest = rest.replaceFirst("^，", "");
        }
    }

    private List<Metric> rank(Map<String, List<Metric>> words) {
        if (rest.endsWith("排个名") && rest.startsWith("按")) {
            rest = rest.replaceFirst("给的", "给");
            for (var dim : dimensions) {
                String end = "给" + dim.name() + "排个名";
                if (rest.endsWith(end)) {
                    Metric by = unique(words, rest.substring(1, rest.length() - end.length()));
                    if (by == null) {
                        return List.of();
                    }
                    groups.add(dim.key());
                    ranking = true;
                    rest = "";
                    return List.of(by);
                }
            }
        }

        return List.of();
    }

    private List<Metric> choose(@Nullable Metric count) {
        String source = ds.name().replaceFirst("(订单|记录|通话|合同|采收)$", "");
        var words = new SpokenMetrics(metrics, this::recordCount).names();
        normalize(count);
        if (rest.endsWith("排个名")) {
            return rank(words);
        }
        if (rest.contains("相当于") && rest.endsWith("的百分之几")) {
            String[] pair = rest.replaceFirst("的百分之几$", "").split("相当于", -1);
            if (pair.length != 2) {
                return List.of();
            }
            return ratio(unique(words, pair[0]), unique(words, pair[1]));
        }
        if (rest.contains("平均每")) {
            return average(words, count, source);
        }
        if (count != null) {
            var special = records(count, words);
            if (!special.isEmpty()) {
                return special;
            }
        }
        return simpleMetric(words, count, source);
    }

    private List<Metric> simpleMetric(
            Map<String, List<Metric>> words, @Nullable Metric count, String source) {
        var metric = consumeMetric(words);
        if (metric == null) {
            return List.of();
        }
        if (!rows.isEmpty() && count != null && !metric.equals(count)) {
            if (!take(count.name().replaceFirst("数$", "") + "，")) {
                return List.of();
            }
        }
        if (first && count != null && groups.isEmpty()) {
            String noun = count.name().replaceFirst("数$", "");
            single = take("单份" + noun) || take("一笔" + noun) || take("的一笔" + noun);
        }
        if (single) {
            rest = rest.replaceFirst("是多少钱$", "");
        }
        if (rest.contains("有哪些")) {
            if (source.length() >= 2 && rest.startsWith(source)) {
                rest = rest.substring(source.length());
            }
            aggregateLimit(metric);
        }
        return List.of(metric);
    }

    private void aggregateLimit(Metric metric) {
        String unit = metric.unit();
        if (unit == null) {
            return;
        }
        for (var d : dimensions) {
            var match =
                    Pattern.compile(
                                    "^(?:超过|大于)([0-9]{1,9})"
                                            + Pattern.quote(unit)
                                            + "的"
                                            + Pattern.quote(d.name())
                                            + "有哪些$")
                            .matcher(rest);
            if (match.matches()) {
                groups.add(d.key());
                thresholds.add(
                        new Threshold(metric.key(), "gt", new BigDecimal(match.group(1)), null));
                rest = "";
                return;
            }
        }
    }

    private List<Metric> ratio(@Nullable Metric above, @Nullable Metric below) {
        if (above == null || below == null || above.equals(below)) {
            return List.of();
        }
        rest = "";
        calc = QuestionFrame.RATIO;
        return List.of(above, below);
    }

    private static @Nullable Metric unique(Map<String, List<Metric>> words, String name) {
        var choices = words.getOrDefault(name, List.of()).stream().distinct().toList();
        return choices.size() == 1 ? choices.getFirst() : null;
    }

    private List<Metric> average(
            Map<String, List<Metric>> words, @Nullable Metric count, String source) {
        String body = rest;
        if (source.length() >= 2 && body.startsWith(source)) {
            body = body.substring(source.length());
        }
        if (body.endsWith("的是")) {
            body = body.substring(0, body.length() - 2);
        }
        var request = Pattern.compile("^平均每(单|份合同|通电话|个工)(.+)$").matcher(body);
        if (!request.matches()) {
            return List.of();
        }
        String per = request.group(1);
        String what = request.group(2).replaceFirst("(?:多少钱|多少元)$", "");
        if (what.endsWith("多少") && !what.endsWith("成交多少")) {
            what = what.substring(0, what.length() - 2);
        }
        if (per.equals("个工") && what.endsWith("多少公斤")) {
            return ratio(unique(words, what), unique(words, "用工人数"));
        }
        if (per.equals("单") && what.equals("成交")) {
            return ratio(unique(words, "成交额"), unique(words, "订单数"));
        }
        if (count == null) {
            return List.of();
        }
        if (per.equals("单") && count.name().endsWith("订单数")) {
            return ratio(unique(words, what), count);
        }
        if (per.equals("份合同") && count.name().endsWith("合同数")) {
            return ratio(unique(words, what), count);
        }
        if (per.equals("通电话") && count.name().equals("通话数") && what.equals("打多少分钟")) {
            return ratio(unique(words, "通话分钟"), count);
        }
        return List.of();
    }

    private boolean qualifiedCount(Metric count, String noun) {
        if (!count.unit().isBlank()) {
            String suffix = "(?:一共)?(?:有多少|有几|多少|几)" + Pattern.quote(count.unit()) + "$";
            if (!rows.isEmpty()
                    && rest.matches(
                            "(?:"
                                    + Pattern.quote(ds.name())
                                    + "|"
                                    + Pattern.quote(noun)
                                    + ")?的?"
                                    + suffix)) {
                rest = "";
                return true;
            }
            var state =
                    Pattern.compile(
                                    "^(?:"
                                            + Pattern.quote(ds.name())
                                            + "|"
                                            + Pattern.quote(noun)
                                            + ")(?:里|中)(.{1,12})的"
                                            + suffix)
                            .matcher(rest);
            if (state.matches()
                    && RecordStatus.bind(
                            state.group(1), dimensions, ds, model, scope, queries, filters)) {
                rest = "";
                return true;
            }
        }
        return false;
    }

    private List<Metric> records(Metric count, Map<String, List<Metric>> words) {
        String noun = count.name().replaceFirst("数$", "");
        if (qualifiedCount(count, noun)) {
            return List.of(count);
        }
        if (noun.endsWith("记录") && rest.endsWith("的" + noun)) {
            detail = true;
            rest = rest.substring(0, rest.length() - noun.length() - 1);
            return List.of(count);
        }
        if (rest.endsWith("明细") || rest.endsWith("记录") || rest.endsWith("列出来")) {
            var m =
                    Pattern.compile(
                                    "(?:的|经手的)?(?:"
                                            + Pattern.quote(noun)
                                            + "|"
                                            + Pattern.quote(ds.name())
                                            + ")?(?:明细|记录|列出来)$")
                            .matcher(rest);
            if (m.find() && (rest.contains(noun) || rest.contains(ds.name()))) {
                rest = m.replaceFirst("").replaceFirst("^把", "");
                detail = true;
                return List.of(count);
            }
        }
        if (rest.equals("分别占多大比例") && groups.size() == 1) {
            rest = "";
            separate = false;
            calc = QuestionFrame.SHARE;
            return List.of(count);
        }
        if (noun.endsWith("合同") && take("租了几次")) {
            return List.of(count);
        }
        if (noun.endsWith("订单") && rest.equals(noun.replaceFirst("订单$", "") + "有多少单")) {
            rest = "";
            return List.of(count);
        }
        if (noun.contains("通话")) {
            return calls(count, words);
        }
        if (noun.endsWith("订单") && rest.matches(".*取消了(?:多少|几)单")) {
            rest = rest.replaceFirst("取消了(?:多少|几)单", "已取消");
            return List.of(count);
        }
        return List.of();
    }

    /** 未打分是缺失值，零分是有效评分，两者不能互换。 */
    private List<Metric> unrated(Metric count) {
        if (!rest.matches("有?(?:多少|几)通电话(?:客户)?(?:没有打分|未评分)")) {
            return List.of();
        }
        var scores =
                ds.fields().stream()
                        .filter(f ->
                                f.sensitivity() <= scope.clearance()
                                        && f.description() != null
                                        && f.description().endsWith("评分")
                                        && f.semanticType()
                                                == io.staffos.semantic.model.Enums.SemanticType
                                                        .MEASURE)
                        .toList();
        if (scores.size() != 1) {
            return List.of();
        }
        var field = scores.getFirst();
        rows.add(
                new Extra.RowLimit(
                        field.key(), field.description(), "记录", "is_null", BigDecimal.ZERO, ""));
        rest = "";
        return List.of(count);
    }

    private List<Metric> calls(Metric count, Map<String, List<Metric>> words) {
        if (rest.contains("没有打分") || rest.contains("未评分")) {
            return unrated(count);
        }
        if (rest.matches("最长的?一通(?:客服)?电话(?:打了)?多少分钟")) {
            Metric duration = unique(words, "通话分钟");
            if (duration == null) {
                return List.of();
            }
            single = true;
            first = true;
            rest = "";
            return List.of(duration);
        }
        if (take("各打来多少通电话") || take("电话，各有多少") || take("电话，有多少")) {
            return List.of(count);
        }

        if (rest.contains("电话")) {
            return phoneConditions(count, words);
        }
        return List.of();
    }

    private List<Metric> phoneConditions(Metric count, Map<String, List<Metric>> words) {
        var duration = unique(words, "通话分钟");
        var both = CALL_TOTAL.matcher(rest);
        if (duration != null && both.find()) {
            rest = rest.substring(0, both.start());
            return List.of(count, duration);
        }
        if (rest.matches(".*(?:没有解决|解决了|已解决).*")) {
            var field = dimensions.stream().filter(d -> d.name().equals("是否解决")).toList();
            if (field.size() != 1) {
                return List.of();
            }
            boolean no = rest.contains("没有解决");
            String value = no ? "否" : "是";
            var known = queries.values(field.getFirst().key(), ds, model, scope, List.of(value));
            if (known.isEmpty() || !known.get().values().contains(value)) {
                return List.of();
            }
            filters.put(field.getFirst().key(), List.of(value));
            rest = rest.replaceFirst("没有解决的?|已解决的?|解决了", "");
        }
        if (rest.matches(".*(?:接了|打进来的|打来|的)?电话(?:有)?(?:多少|几)通$")) {
            rest = rest.replaceFirst("(?:接了|打进来的|打来|的)?电话有?(多少|几)通$", "").replaceFirst("^因为", "");
            return List.of(count);
        }
        if (take("多少通电话")) {
            return List.of(count);
        }
        return List.of();
    }

    private boolean take(String part) {
        if (!rest.contains(part)) {
            return false;
        }
        if (part.equals("最低") || part.equals("最少")) {
            lowest = true;
        }
        rest = rest.replaceFirst(Pattern.quote(part), "");
        return true;
    }

    private void group(Dimension d) {
        String name = d.name();
        String aliases =
                switch (name) {
                    case "门店" -> "门店|店";
                    case "省份" -> "省份|省";
                    case "设备类型" -> "设备类型|设备";
                    case "坐席组" -> "坐席组|组";
                    default -> Pattern.quote(name);
                };
        String prefix = first ? "(?:哪个|哪种|哪家|哪些|哪个|各|每个)" : "(?:各个|各种|各家|每家|每个|每种|各)";
        var source = ds.name().replaceFirst("(订单|记录|通话|合同|采收)$", "");
        String qualifier = source.length() >= 2 ? "(?:" + Pattern.quote(source) + ")?" : "";
        var m = Pattern.compile(prefix + qualifier + "(?:" + aliases + ")(?:的)?").matcher(rest);
        if (m.find()) {
            groups.add(d.key());
            rest = m.replaceFirst("");
        }
    }

    private boolean recordCount(Metric metric) {
        var c = model.caliber(metric.defaultCaliber()).orElseThrow();
        var a = c.aggregation();
        return a != null
                && a.fn() == AggFunction.COUNT
                && c.filters().isEmpty()
                && ds.field(a.field())
                        .filter(f -> f.sensitivity() <= scope.clearance())
                        .isPresent();
    }

    private @Nullable Metric consumeMetric(Map<String, List<Metric>> words) {
        for (String name :
                words.keySet().stream()
                        .sorted(Comparator.comparingInt(String::length).reversed())
                        .toList()) {
            if (!rest.contains(name)) {
                continue;
            }
            var matches = words.get(name).stream().distinct().toList();
            if (matches.size() != 1) {
                return null;
            }
            var m = matches.getFirst();
            take(name);
            return m;
        }
        return null;
    }

    private boolean exclude() {
        if (rest.startsWith("除了") && rest.contains("其他")) {
            String[] parts = rest.split("，其他", -1);
            if (parts.length != 2) {
                return false;
            }
            String term = parts[0].substring(2);
            var matches = dimensions.stream().filter(d -> d.findValue(term).isPresent()).toList();
            if (matches.size() != 1) {
                return false;
            }
            var d = matches.getFirst();
            var suffix = parts[1].replaceFirst("^" + Pattern.quote(d.name()), "");
            if (d.name().equals("门店")) {
                suffix = suffix.replaceFirst("^店", "");
            }
            rest = suffix;
            excluded.put(d.key(), List.of(d.normalize(term)));
        }
        return true;
    }

    private boolean residual() {
        String source = ds.name().replaceFirst("(订单|记录|通话|合同|采收)$", "");
        if (!exclude()) {
            return false;
        }
        if (groups.size() >= 2 && rest.equals("在上的")) {
            rest = "";
        }
        if (!consumeValues()) {
            return false;
        }

        if (source.length() >= 2 && rest.contains(source)) {
            take(source);
        }
        if (separate && groups.isEmpty()) {
            if (filters.size() != 1 || filters.values().iterator().next().size() < 2) {
                return false;
            }
            groups.add(filters.keySet().iterator().next());
        }
        if (rest.contains("加起来") && filters.values().stream().noneMatch(v -> v.size() > 1)) {
            return false;
        }
        return connective();
    }

    private boolean connective() {
        if (filters.size() >= 2 && rest.equals("在上")) {
            rest = "";
        }
        if (!filters.isEmpty() && rest.endsWith("各有多少")) {
            rest = rest.replaceFirst("各有多少$", "有多少");
        }
        if (!filters.isEmpty() && rest.equals("的客户")) {
            rest = "";
        }
        if (rest.equals("果") && ds.name().contains("果") && filters.size() == 1) {
            rest = "";
        }
        return rest.matches("(?:的|了多少|合计|一共|总共|分别|各是|是多少|多少|有多少|收了|加起来|[，,、和])*+");
    }

    /** 只复用目录及本次受权查询已找到的值。同词多义和缩写重叠时保留反问。 */
    private boolean consumeValues() {
        Map<String, List<String>> hits = hits();
        return applyValues(hits);
    }

    private Map<String, List<String>> hits() {
        Map<String, List<String>> hits = new LinkedHashMap<>();
        for (var d : dimensions) {
            if (d.name().endsWith("状态") && rest.matches(".*已(?:取消|退单).*")) {
                var states = queries.values(d.key(), ds, model, scope, List.of("已取消", "已退单"));
                if (states.isPresent()) {
                    for (String v : states.get().values()) {
                        if (rest.contains(v)) {
                            hits.computeIfAbsent(v, k -> new ArrayList<>()).add(d.key());
                        }
                    }
                }
            }
            for (var v : d.values()) {
                String word = v.value();
                if (word.length() >= 2 && rest.contains(word)) {
                    hits.computeIfAbsent(word, k -> new ArrayList<>()).add(d.key());
                }
            }
        }
        return hits;
    }

    private boolean applyValues(Map<String, List<String>> hits) {
        for (var word :
                hits.keySet().stream()
                        .sorted(Comparator.comparingInt(String::length).reversed())
                        .toList()) {
            if (!rest.contains(word)) {
                continue;
            }
            var keys = hits.get(word).stream().distinct().toList();
            if (keys.size() != 1) {
                return false;
            }
            var key = keys.getFirst();
            String label = model.dimension(key).orElseThrow().name();
            if (label.equals("客户等级") && take(word + "客户")
                    || label.equals("客户行业") && take(word + "行业")) {
                filters.computeIfAbsent(key, k -> new ArrayList<>()).add(word);
                continue;
            }
            if (!take(word + label)) {
                take(word);
            }
            filters.computeIfAbsent(key, k -> new ArrayList<>()).add(word);
        }
        return true;
    }
}
