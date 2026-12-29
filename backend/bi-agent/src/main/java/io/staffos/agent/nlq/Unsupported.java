package io.staffos.agent.nlq;

import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.common.Scope;
import io.staffos.semantic.model.Dataset;
import io.staffos.semantic.model.Dimension;
import io.staffos.semantic.model.Enums.Additivity;
import io.staffos.semantic.model.Enums.AggFunction;
import io.staffos.semantic.model.Metric;
import io.staffos.semantic.model.MetricCaliber;
import io.staffos.semantic.model.SemanticModel;
import io.staffos.semantic.service.SemanticSearch;
import io.staffos.semantic.service.SemanticSearch.Hit;
import io.staffos.semantic.service.SemanticSearch.Kind;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Objects;
import java.util.regex.MatchResult;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;

/**
 * Conditions a question states but a {@link QuestionFrame} cannot hold: holidays, two periods at
 * once, limits on a change, unknown groupings and words nobody recognized. Leaving one out would
 * show a number for another question, so the user is asked instead.
 */
final class Unsupported {
    private static final Pattern BY =
            Pattern.compile(
                    "按照?(\\p{IsHan}{2,8}?)(?:维度)?来?(?=看|拆|分|统计|汇总|展示|对比|查看|[，,。？?！!\\s]|$)");

    /** Words after 按 or 各 that do not name a dimension. */
    private static final Pattern NOT_A_GROUP =
            Pattern.compile(
                    "^[项种类自位方级]|^一?下$|^是?多少|小时|分钟|时段|天|日|周|星期|月|季|年|时间|顺序|排名|排序|降序|升序|倒序|正序|趋势|口径|情况|数据|结果|维度|指标|^(?:变化|变动|增减|增长|下降)(?:量|额|金额|率|幅度)$");

    /** A limit in a yes-or-no question needs no filter: the figure answers it. */
    static final Pattern YES_NO = Pattern.compile("吗|是否|有没有|能不能|了没|是不是|没有[？?]?$");

    /** What taking a condition out leaves behind. */
    private static final String DANGLING =
            "(?:在|超过|超出|高于|低于|大于|小于|多于|少于|不到)(?=的|$)|^[的，,、]+|(?<=[，,、的])的|[，,、\\s]*(?:按照?|分|每|(?:只|仅)(?:算|看|统计|要|限)?)$|[，,、的]+$|[（(]\\s*(?:(?:只|仅)(?:算|看|统计|要|限)?)?\\s*[）)]";

    private static final Pattern NOW = Pattern.compile("截[至止]目前|到目前为止|目前|现在|当前|眼下|最新|所有|全部");
    private static final Pattern HISTORY =
            Pattern.compile("全部历史|历史全部|全历史|历史累计|不限时间|不限日期|有记录以来|历年累计");

    private static final int MAX_OPTIONS = 4;

    private Unsupported() {}

    /**
     * One message and what was recognized in it.
     *
     * @param question the message
     * @param plain the message with metric names blanked out, as long as the message
     * @param unread the message with everything recognized blanked out, as long as the message
     * @param hits the names recognized
     * @param metrics the metrics asked for, or the previous answer's for a follow-up
     * @param conditions exclusions and limits
     * @param range the period the answer would cover
     * @param compare the comparison the answer would make, or null
     * @param calc what the message asks to calculate
     * @param lists whether the answer lists groups or periods, so that a limit can apply
     * @param followUp whether the message changes the previous answer
     */
    record Asked(
            String question,
            String plain,
            String unread,
            List<Hit> hits,
            List<String> metrics,
            Conditions conditions,
            TimePhrases.@Nullable Range range,
            @Nullable String compare,
            Calculations.Said calc,
            boolean lists,
            boolean followUp,
            Day today) {}

    /** The question to ask about the first such condition, or null when there is none. */
    static ParseOutcome.@Nullable Clarify find(Asked a, SemanticModel model, Scope scope) {
        Arithmetic sum = Arithmetic.find(a.question(), a.plain());
        if (sum != null) {
            return questions("还不能直接计算「" + sum.said() + "」，可以先看原始数值：", a, List.of(sum.listed()));
        }
        ParseOutcome.Clarify time =
                Leftover.leftOut(a.question(), a.unread()) != null
                        ? unread(a, model, scope)
                        : time(a);
        if (time != null) {
            return time;
        }
        ParseOutcome.Clarify since = since(a, model, scope);
        if (since != null) {
            return since;
        }
        ParseOutcome.Clarify limit = limit(a);
        if (limit != null) {
            return limit;
        }
        ParseOutcome.Clarify share = shareChange(a);
        if (share != null) {
            return share;
        }
        ParseOutcome.Clarify group = group(a.question(), a.hits(), a.metrics(), model, scope);
        if (group != null) {
            return group;
        }
        ParseOutcome.Clarify computed = computed(a);
        return computed != null ? computed : unread(a, model, scope);
    }

    /** Whether a model's query states what the rules could not, so its answer may be shown. */
    static boolean stated(Asked a, QuestionFrame f, SemanticModel model, Scope scope) {
        Conditions c = a.conditions();
        // 变化的对照期和含糊的阈值必须由用户确认，模型能生成合法查询并不代表用户选定了环比。
        if (Arithmetic.find(a.question(), a.plain()) != null
                || c.unclear() != null
                || (a.compare() == null && c.ofChange())) {
            return false;
        }
        var range = TimePhrases.Range.of(f);
        boolean timed =
                time(a) == null
                        && (a.range() == null
                                ? range == null
                                : range != null && a.range().samePeriod(range));
        boolean compared =
                TimePhrases.unsupportedCompare(a.plain(), a.range(), a.today()) == null
                        && Objects.equals(a.compare(), f.compare());
        return timed
                && compared
                && (c.limit() == null || !f.thresholds().isEmpty())
                && unknownGroup(a.question(), a.hits()) == null
                && explained(a, f, model, scope)
                && Leftover.computed(a.unread(), a.compare() != null) == null
                && Objects.equals(a.calc().calc(), f.calc());
    }

    /** 计量冲突和未知词不能靠增加指标或任意筛选消除。 */
    private static boolean explained(Asked a, QuestionFrame f, SemanticModel model, Scope scope) {
        List<Leftover.Word> unmet = MetricRequirements.unmet(a, model, f.metrics());
        var excluded = new LinkedHashMap<>(a.conditions().excluded());
        for (Leftover.Word word : unmet) {
            if (word.target() != null) {
                return false;
            }
            if (word.text().equals("线上")) {
                // 只接受目录中实际存在的反向取值，不能用新增的大区等筛选替代。
                var channels =
                        model.dimensions().stream()
                                .filter(d -> SemanticSearch.visible(model, d.domain(), scope))
                                .filter(d ->
                                        d.name().equals("渠道")
                                                && d.values().stream()
                                                        .anyMatch(v -> v.value().equals("线下")))
                                .map(Dimension::key)
                                .toList();
                if (channels.size() != 1
                        || excluded.putIfAbsent(channels.getFirst(), List.of("线下")) != null) {
                    return false;
                }
            } else if (!a.metrics().isEmpty()
                    || !MetricRequirements.describes(word, model, f.metrics())) {
                return false;
            }
        }
        return f.excluded().equals(excluded);
    }

    // ------------------------------------------------------------------ analysis plans

    /**
     * Refuses what an analysis plan cannot take over from a question: calculated figures and limits.
     */
    static void inPlan(QuestionFrame f) {
        String calc = f.calc();
        if (calc != null) {
            throw new BiException(
                    ErrorCode.INVALID_QUERY, "归因分析还不能分析" + FrameText.calc(calc) + "，请改为指标本身后重试");
        }
        if (!f.thresholds().isEmpty() || !f.extra().rows().isEmpty()) {
            throw new BiException(ErrorCode.INVALID_QUERY, "归因分析还不能按指标大小筛选，请去掉这个条件后重试");
        }
        if (f.extra().days() != null) {
            throw new BiException(ErrorCode.INVALID_QUERY, "归因分析还不能只看工作日或节假日，请去掉这个条件后重试");
        }
        Dates dates = f.dates();
        if (dates != null && dates.holiday() != null && "yoy".equals(f.compare())) {
            throw new BiException(ErrorCode.INVALID_QUERY, "归因分析还不能和去年的同一节日对比，请改为环比后重试");
        }
        if (!f.extra().withSorted(null).none()) {
            throw new BiException(ErrorCode.INVALID_QUERY, "归因分析还不能使用「或」、连续变化或明细，请改为单个指标和简单筛选后重试");
        }
    }

    // ------------------------------------------------------------------ time

    private static ParseOutcome.@Nullable Clarify time(Asked a) {
        String phrase = TimePhrases.unsupported(a.plain(), a.today());
        if (phrase != null) {
            if (phrase.matches("截[至止]到?昨[天日]")) {
                return revise(a, "指定的截止日早于周期开始，请确认起止日期。");
            }
            String ask = "「" + phrase + "」还不能直接查询，";
            if (phrase.endsWith("节假日") && !a.today().holidays().years().isEmpty()) {
                return replace(
                        "「节假日」可以只算法定节假日，也可以包含周末，你想看哪一种？",
                        phrase,
                        List.of(
                                new ParseOutcome.Clarify.Option("法定节假日", "法定节假日"),
                                new ParseOutcome.Clarify.Option("休息日（含周末）", "休息日")));
            }
            // 「上周工作日」去掉后半句仍是完整的时间。
            return a.range() != null && !a.followUp()
                    ? questions(ask + "可以先看整段时间：", a, List.of(a.question().replace(phrase, "")))
                    : times(a, ask, phrase);
        }
        if (a.range() == null && TimePhrases.needsCompareUnit(a.plain())) {
            return new ParseOutcome.Clarify(
                    "未指定时间范围，想看日环比、周环比还是月环比？",
                    "replace",
                    "环比",
                    Stream.of("日环比", "周环比", "月环比")
                            .map(x -> new ParseOutcome.Clarify.Option(x, x))
                            .toList());
        }
        String compare = TimePhrases.unsupportedCompare(a.plain(), a.range(), a.today());
        if (compare != null) {
            return replace(
                    "季度和年度还不能和上一期比较（「" + compare + "」），可以改看同比：",
                    compare,
                    List.of(new ParseOutcome.Clarify.Option("同比", "同比")));
        }
        List<String> single = TimePhrases.oneRangeEach(a.plain(), a.question(), a.today());
        if (!single.isEmpty() && TimePhrases.dayInsideName(a.plain(), a.today())) {
            return revise(a, "日期和业务名称可能重叠，请编辑原问题，分别说明日期范围和完整名称。");
        }
        return single.isEmpty() ? null : questions("一次只能看一个时间范围，你想先看哪一个？", a, single);
    }

    /** 「目前在租的合同」可能很早就已签订。当前状态与一段时间内新增的记录不能混用。 */
    private static ParseOutcome.@Nullable Clarify since(Asked a, SemanticModel model, Scope scope) {
        if (a.range() != null || a.followUp()) {
            return null;
        }
        // 「所有场站目前有多少订单」里「所有」说的是场站，还要看后面的「目前」。
        String now =
                NOW.matcher(a.plain())
                        .results()
                        .filter(m -> !named(m, a))
                        .map(MatchResult::group)
                        .findFirst()
                        .orElse(null);
        boolean history = HISTORY.matcher(a.plain()).results().anyMatch(m -> !named(m, a));
        if (now == null && !history) {
            return null;
        }
        if ("最新".equals(now)) {
            boolean snapshots =
                    a.metrics().stream()
                            .allMatch(k ->
                                    model.metric(k)
                                            .map(Metric::defaultCaliber)
                                            .flatMap(model::caliber)
                                            .filter(c -> c.additivity() == Additivity.SEMI_ADDITIVE)
                                            .isPresent());
            return snapshots ? null : revise(a, "「最新」没有说明要统计哪一天或哪一段时间。请明确日期范围。");
        }
        if (a.metrics().stream()
                .flatMap(k -> model.datasetsOf(k).stream())
                .allMatch(k -> model.dataset(k).filter(Dataset::questionFile).isPresent())) {
            return null;
        }
        if (history || "所有".equals(now) || "全部".equals(now)) {
            return revise(a, "请选择明确的统计起止日期，不能把全部历史缩短为默认周期。");
        }
        if (!records(a.metrics(), model, scope)) {
            return null;
        }
        return new ParseOutcome.Clarify(
                "「" + now + "」需要区分当前状态和期间发生的记录。若按当前状态统计，请说明具体状态；按发生日期统计可选时间范围：",
                "replace",
                now,
                Stream.of("本月", "今年", "去年以来")
                        .map(x -> new ParseOutcome.Clarify.Option(x, x))
                        .toList());
    }

    /** 「当前状态」是字段名，「所有渠道」说的是渠道，都不是时间。 */
    private static boolean named(MatchResult word, Asked a) {
        boolean every = word.group().matches("所有|全部");
        return a.hits().stream()
                .anyMatch(h ->
                        h.matchedText().contains(word.group())
                                || every
                                        && h.kind() == Kind.DIMENSION
                                        && a.question().startsWith(h.matchedText(), word.end()));
    }

    /** 指标取自一行一张单据的表，或者本身就是在数有多少条。 */
    private static boolean records(List<String> metrics, SemanticModel model, Scope scope) {
        return RecordTable.of(model, scope).stream().anyMatch(t -> t.holds(metrics, model))
                || metrics.stream()
                        .flatMap(k -> model.metric(k).stream())
                        .map(Metric::defaultCaliber)
                        .filter(Objects::nonNull)
                        .flatMap(id -> model.caliber(id).stream())
                        .map(MetricCaliber::aggregation)
                        .filter(Objects::nonNull)
                        .anyMatch(x ->
                                x.fn() == AggFunction.COUNT
                                        || x.fn() == AggFunction.COUNT_DISTINCT);
    }

    private static ParseOutcome.Clarify times(Asked a, String ask, String phrase) {
        boolean explicit = TimeChoice.explicit(phrase);
        if (explicit) {
            if (!TimeChoice.complete(a.question(), phrase)) {
                return revise(a, ask + "请说明完整的起止日期和统计范围。");
            }
            ask += "选择下方时间将替换整个时间条件，请确认范围后再选。";
        } else {
            ask += "请改选时间范围：";
        }
        return new ParseOutcome.Clarify(
                ask,
                "replace",
                phrase,
                TimePhrases.instead(phrase).stream()
                        .map(x -> new ParseOutcome.Clarify.Option(x, x))
                        .toList(),
                !explicit);
    }

    // ------------------------------------------------------------------ limits

    private static ParseOutcome.@Nullable Clarify limit(Asked a) {
        String words = a.conditions().limit();
        if (words == null) {
            return null;
        }
        // 比较两端的指标可能在条件解析中被空格遮住，不能用掩码片段改写原句。
        String unclear = a.conditions().unclear();
        if (unclear != null && !a.question().contains(unclear)) {
            return revise(a, "无法完整保留比较条件，请编辑原问题，明确要比较的指标、计算方式和筛选条件。");
        }
        if (!a.lists()) {
            return YES_NO.matcher(a.question()).find()
                    ? null
                    : questions(
                            "「" + words + "」需要和分组一起使用，例如“各省份”。可以先看全部：",
                            a,
                            List.of(a.question().replace(words, "")));
        }
        if (unclear != null) {
            String instead = a.conditions().instead();
            return instead != null
                    ? replace(
                            "比率的变化按百分点计算，「" + unclear + "」可以改为：",
                            unclear,
                            List.of(new ParseOutcome.Clarify.Option(instead, instead)))
                    : questions(
                            "还不能按「" + unclear + "」筛选或排序，可以先看全部：",
                            a,
                            List.of(without(a.question(), unclear)));
        }
        if (!a.conditions().ofChange() || a.compare() != null) {
            return null;
        }
        List<ParseOutcome.Clarify.Option> against = new ArrayList<>();
        if (TimePhrases.previous(a.range(), a.today()) != null) {
            against.add(new ParseOutcome.Clarify.Option("环比" + words, "环比" + words));
        }
        against.add(new ParseOutcome.Clarify.Option("同比" + words, "同比" + words));
        return replace("「" + words + "」要和哪一期比较？", words, against);
    }

    /** 「占比的变化」没说和哪一期比。带趋势时逐期列出占比，本身就能看到变化。 */
    private static ParseOutcome.@Nullable Clarify shareChange(Asked a) {
        // 占比在 plain 里已经抹掉，从原句里找。
        String words = a.calc().shareChange() ? Calculations.shareChange(a.question()) : null;
        if (words == null
                || a.compare() != null
                || TimePhrases.grain(a.plain(), a.range(), a.hits()) != null) {
            return null;
        }
        List<ParseOutcome.Clarify.Option> against = new ArrayList<>();
        if (TimePhrases.previous(a.range(), a.today()) != null) {
            against.add(new ParseOutcome.Clarify.Option("占比环比", "占比环比"));
        }
        against.add(new ParseOutcome.Clarify.Option("占比同比", "占比同比"));
        return replace("「" + words.strip() + "」要和哪一期比较？", words, against);
    }

    /** The question without a limit; 环比下降最多 leaves 环比, which can still be shown. */
    private static String without(String question, String limit) {
        boolean other = question.contains("环比") && question.contains("同比");
        String kept = !other && limit.matches("(?:环比|同比).+") ? limit.substring(0, 2) : "";
        return question.replaceFirst(
                Pattern.quote(limit) + "(?:并且|而且|同时|且|但是?)?", Matcher.quoteReplacement(kept));
    }

    // ------------------------------------------------------------------ unread words

    private static ParseOutcome.@Nullable Clarify computed(Asked a) {
        String word = Leftover.computed(a.unread(), a.compare() != null);
        if (word == null) {
            return null;
        }
        if (Leftover.rate(word)) {
            var options = new ArrayList<ParseOutcome.Clarify.Option>();
            if (TimePhrases.previous(a.range(), a.today()) != null) {
                options.add(new ParseOutcome.Clarify.Option("环比", "环比"));
            }
            options.add(new ParseOutcome.Clarify.Option("同比", "同比"));
            return replace("「" + word + "」要和哪一期比较？", word, options);
        }
        return questions(
                "还不能直接计算「" + word + "」，可以先看原始数值：", a, List.of(a.question().replace(word, "")));
    }

    private static ParseOutcome.@Nullable Clarify unread(
            Asked a, SemanticModel model, Scope scope) {
        List<Leftover.Word> words = MetricRequirements.unmet(a, model, a.metrics());
        if (words.isEmpty()) {
            return null;
        }
        String names =
                words.stream()
                        .map(w -> "「" + w.text() + "」")
                        .distinct()
                        .collect(Collectors.joining());
        String problem = MetricRequirements.explain(words, names, model, scope);
        if (a.followUp()) {
            // 此轮单独指定了时间和业务词，不能把上轮的指标或日期当成改问选项。
            if (TimePhrases.range(a.plain(), a.today()) != null
                    && !RuleBasedQuestionParser.wordedAsFollowUp(a.question())
                    && a.hits().stream().noneMatch(h -> h.kind() == SemanticSearch.Kind.METRIC)) {
                return RuleBasedQuestionParser.clarifyNoMetric(a.question(), model, scope);
            }
            List<ParseOutcome.Clarify.Option> splits =
                    splits(a.metrics(), model, scope).stream()
                            .map(x ->
                                    new ParseOutcome.Clarify.Option("按" + x + "拆开", "按" + x + "拆开"))
                            .toList();
            if (splits.isEmpty()) {
                throw new BiException(ErrorCode.INVALID_QUERY, problem + "，请换个说法后重新提问");
            }
            return replace(problem + "，请换个说法，或者改为：", a.question(), splits);
        }
        String rest = MetricRequirements.without(a.question(), words);
        if (rest.matches("(?s).*花了?多少[？?，,。\\s]*$")) {
            return replace(problem + "。请说明要统计的费用指标。", a.question(), List.of());
        }
        return questions(problem + "。可以改问：", a, List.of(rest));
    }

    private static ParseOutcome.Clarify revise(Asked a, String reason) {
        return new ParseOutcome.Clarify(reason, "revise", a.question(), List.of());
    }

    private static ParseOutcome.Clarify questions(String ask, Asked a, List<String> questions) {
        var options =
                questions.stream()
                        .map(x -> x.strip().replaceAll(DANGLING, ""))
                        .filter(x -> !x.isEmpty() && !x.equals(a.question().strip()))
                        .map(x -> new ParseOutcome.Clarify.Option(x, x))
                        .toList();
        return options.isEmpty()
                ? revise(a, "没有能保留原有条件的改问，请编辑原问题并确认范围和口径。")
                : replace(ask, a.question(), options);
    }

    // ------------------------------------------------------------------ groupings

    private static ParseOutcome.@Nullable Clarify group(
            String question,
            List<Hit> hits,
            List<String> metrics,
            SemanticModel model,
            Scope scope) {
        String word = unknownGroup(question, hits);
        if (word == null) {
            return null;
        }
        var options =
                splits(metrics, model, scope).stream()
                        .map(x -> new ParseOutcome.Clarify.Option(x, x))
                        .toList();
        if (options.isEmpty()) {
            throw new BiException(ErrorCode.INVALID_QUERY, "没有识别到「" + word + "」这个维度，请调整后重新提问");
        }
        return replace("没有识别到「" + word + "」这个维度，可以换成：", word, options);
    }

    /** Names of the dimensions every metric can be split by. */
    private static List<String> splits(List<String> metrics, SemanticModel model, Scope scope) {
        return splitKeys(metrics, model, scope).stream()
                .map(d -> FrameText.dimName(model, d))
                .distinct()
                .limit(MAX_OPTIONS)
                .toList();
    }

    /** The dimensions every metric can be split by. */
    static List<String> splitKeys(List<String> metrics, SemanticModel model, Scope scope) {
        var sources =
                metrics.stream().flatMap(k -> model.datasetsOf(k).stream()).distinct().toList();
        return model.dimensions().stream()
                .filter(d -> SemanticSearch.visible(model, d.domain(), scope))
                .filter(d ->
                        sources.stream()
                                .allMatch(k ->
                                        model.dataset(k)
                                                .flatMap(ds -> ds.fieldForDimension(d.key()))
                                                .isPresent()))
                .map(Dimension::key)
                .toList();
    }

    private static @Nullable String unknownGroup(String question, List<Hit> hits) {
        String metrics =
                hits.stream()
                        .filter(h -> h.kind() == Kind.METRIC)
                        .map(h -> Pattern.quote(h.matchedText()) + "|")
                        .collect(Collectors.joining());
        Pattern each =
                Pattern.compile(
                        "(?:各个?|每个|每家|每种|每类|每处|不同|哪个|哪些|哪家|(?<![部积得评百])分(?![布别析类组]))(\\p{IsHan}{2,8}?)(?="
                                + metrics
                                + "的|呢|[\\s，,。？?！!A-Za-z]|$)",
                        Pattern.CASE_INSENSITIVE);
        // 「哪个省」只有一个字也是分组，漏掉会给出不分组的合计。
        Pattern place =
                Pattern.compile(
                        "哪[个些]([省市区县店仓厂])(?=" + metrics + "[的最是呢\\s，,。？?！!A-Za-z]|$)",
                        Pattern.CASE_INSENSITIVE);
        List<String> words = new ArrayList<>();
        for (Pattern p : List.of(BY, each, place)) {
            Matcher m = p.matcher(question);
            while (m.find()) {
                // 「滨江分馆的」「按图书分类看」里的分是名称的一部分。
                if (!insideName(question, hits, m.start(1))
                        && !insideName(question, hits, m.end(1))) {
                    words.add(kind(m.group(1), hits));
                }
            }
        }
        return words.stream()
                .filter(w -> !NOT_A_GROUP.matcher(w).find() || explicitField(question, w))
                // 「超过各省平均」说的是平均值，不是分组。
                .filter(w -> !w.contains("平均") && !w.contains("均值"))
                .filter(w ->
                        hits.stream()
                                .noneMatch(h ->
                                        w.contains(h.matchedText())
                                                // 「各门店」里的门店是渠道的一个取值，不是分组。
                                                && !(h.kind() == Kind.DIMENSION_VALUE
                                                        && w.equals(h.matchedText()))))
                .min(Comparator.comparingInt(question::indexOf))
                .orElse(null);
    }

    /** 字段名含日期用字时，也要保留明确的未知分组，不能把“分组”本身截成候选。 */
    private static boolean explicitField(String question, String word) {
        return word.length() >= 2
                && !word.matches(".*(?:小时|分钟|日期|时间|季度|年度|月份|星期|工作日|每天|每周|每月|每日|区间|周期|维度|指标).*")
                && question.matches(".*按照?" + Pattern.quote(word) + "(?:分组|拆(?:分|开|解|一下)).*");
    }

    /** 「各类门店」和「各门店」一样，要先认出「门店」。「各类渠道」已经识别为渠道类型时保持原样。 */
    private static String kind(String word, List<Hit> hits) {
        return hits.stream()
                        .anyMatch(h -> h.kind() == Kind.DIMENSION && word.contains(h.matchedText()))
                ? word
                : word.replaceFirst("^[种类](?=\\p{IsHan}{2})", "");
    }

    /** 这个位置是否落在一个已识别的维度或取值中间。 */
    private static boolean insideName(String question, List<Hit> hits, int at) {
        String q = question.toLowerCase(java.util.Locale.ROOT);
        return hits.stream()
                .filter(h -> h.kind() != Kind.METRIC)
                .map(h -> h.matchedText().toLowerCase(java.util.Locale.ROOT))
                .anyMatch(name -> {
                    for (int i = q.indexOf(name); i >= 0; i = q.indexOf(name, i + 1)) {
                        if (i < at && at < i + name.length()) {
                            return true;
                        }
                    }
                    return false;
                });
    }

    private static ParseOutcome.Clarify replace(
            String ask, String text, List<ParseOutcome.Clarify.Option> options) {
        return new ParseOutcome.Clarify(ask, "replace", text, options, true);
    }
}
