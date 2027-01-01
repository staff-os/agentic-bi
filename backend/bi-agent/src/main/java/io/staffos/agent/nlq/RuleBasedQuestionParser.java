package io.staffos.agent.nlq;

import io.staffos.common.Scope;
import io.staffos.language.Vocabulary;
import io.staffos.query.protocol.QueryParser;
import io.staffos.query.time.Today;
import io.staffos.semantic.model.Enums.VerifiedQueryStatus;
import io.staffos.semantic.model.Metric;
import io.staffos.semantic.model.SemanticModel;
import io.staffos.semantic.model.VerifiedQuery;
import io.staffos.semantic.service.SemanticModelLoader;
import io.staffos.semantic.service.SemanticSearch;
import io.staffos.semantic.service.SemanticSearch.Hit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/**
 * Deterministic parser for common questions, used as the fast path and as the fallback when no
 * model is configured. Order: verified queries (exact question) → semantic mentions → time, trend,
 * comparison and ranking phrases. A question with no metric, or with a word that names several
 * metrics, comes back as a clarification.
 *
 * <p>With the previous answer's frame as context, a follow-up ("那华南呢", "换成订单数", "按渠道拆开", "去掉大区筛选")
 * is merged into that frame: what the message names replaces the same kind of condition, everything
 * else is kept.
 */
public final class RuleBasedQuestionParser implements QuestionParser {
    private static final Vocabulary LEXICON = Vocabulary.of("requirements");

    private static final Pattern SIDE_BY_SIDE =
            Pattern.compile(LEXICON.alternatives("previous.compare"));
    private static final Pattern GROUP_HINT =
            Pattern.compile(LEXICON.expand("({{previous.group}})"));
    private static final Pattern FOLLOW_UP =
            Pattern.compile(LEXICON.expand("^\\s*({{previous.prefix}})|呢[\\s？?。!！]*$"));
    private static final Pattern PARTIAL =
            Pattern.compile(LEXICON.expand("^\\s*(?:{{previous.link}})|一起|呢"));
    private static final Pattern NO_COMPARE = Pattern.compile("不(要)?(对比|比较|看环比|看同比)|取消对比");
    private static final Pattern NO_TOP = Pattern.compile("不(要)?排名|取消排名|全部显示");
    private static final String DROP_FILTER = LEXICON.expand("({{previous.remove}})");
    static final Pattern TREND = Pattern.compile("趋势|走势|曲线");
    private static final Pattern NO_LIMIT = Pattern.compile("去掉数值条件|不限(?:数值|大小)");
    private final Today today;
    private final SemanticSearch search = new SemanticSearch();
    private final QueryParser queryParser = new QueryParser();

    /**
     * @param today the day relative and calendar periods are counted from
     */
    public RuleBasedQuestionParser(Today today) {
        this.today = today;
    }

    /** What one message mentions, before it is combined with any context. */
    record Mentions(
            Unsupported.Asked said,
            List<String> metrics,
            Map<String, List<String>> filters,
            List<String> dims,
            Set<String> dropFilters,
            Set<String> dropDims,
            boolean groupHint,
            TimePhrases.@Nullable Range range,
            @Nullable Integer top,
            boolean ascending,
            boolean noCompare,
            boolean noTop,
            boolean noLimit,
            boolean trendOrCompare,
            Extra extra) {

        Mentions with(Extra next) {
            return new Mentions(
                    said,
                    metrics,
                    filters,
                    dims,
                    dropFilters,
                    dropDims,
                    groupHint,
                    range,
                    top,
                    ascending,
                    noCompare,
                    noTop,
                    noLimit,
                    trendOrCompare,
                    next);
        }

        boolean saysAnything() {
            return !metrics.isEmpty()
                    || !filters.isEmpty()
                    || !dims.isEmpty()
                    || !dropFilters.isEmpty()
                    || !dropDims.isEmpty()
                    || !said.conditions().excluded().isEmpty()
                    || said.conditions().limit() != null
                    || said.conditions().measure() != null
                    || said.calc().calc() != null
                    || said.calc().none()
                    || noLimit
                    || !extra.none()
                    || range != null
                    || top != null
                    || noCompare
                    || noTop
                    || trendOrCompare;
        }
    }

    @Override
    public ParseOutcome parse(String question, SemanticModel model, Scope scope) {
        return parse(question, model, scope, Turn.NEW);
    }

    @Override
    public ParseOutcome parse(String question, SemanticModel model, Scope scope, Turn turn) {
        var context = turn.previous();
        if (context != null && turn.choice() == null && context.metrics().size() == 2) {
            var previous = context.metrics();
            for (String ref : List.of("前者", "后者", "前一个指标", "后一个指标")) {
                if (question.contains(ref)) {
                    String key = ref.startsWith("前") ? previous.getFirst() : previous.getLast();
                    var metric =
                            model.metric(key)
                                    .filter(m -> SemanticSearch.queryable(model, m, scope));
                    if (metric.isPresent()) {
                        question = "那" + question.replace(ref, metric.get().name());
                    }
                    break;
                }
            }
        }
        Object recognized = recognize(question, model, scope, turn);
        if (recognized instanceof ParseOutcome.Clarify c) {
            return c;
        }
        Mentions m = (Mentions) recognized;
        QuestionFrame previous = turn.previous();
        if (previous != null
                && (isFollowUp(question, m)
                        || m.metrics().isEmpty() && ExtraRules.totals(question, previous)
                        || ExtraRules.summed(question, m, previous))) {
            ParseOutcome.Clarify unsupported = unsupported(m, previous, model, scope);
            return unsupported != null
                    ? unsupported
                    : followed(
                            FollowUps.merge(question, m, previous, model, scope),
                            question,
                            model,
                            scope);
        }
        if (turn.choice() == null) {
            ParseOutcome verified = verified(question, model, scope);
            if (verified != null) {
                return verified;
            }
        }
        // 已验证问句由管理员核对过，规则表达不了的条件也以它为准，因此放在后面检查。
        ParseOutcome.Clarify unsupported = unsupported(m, null, model, scope);
        return unsupported != null ? unsupported : newQuestion(question, m, model, scope);
    }

    private ParseOutcome followed(
            ParseOutcome merged, String question, SemanticModel model, Scope scope) {
        ParseOutcome.Clarify wrong =
                merged instanceof ParseOutcome.Understood u
                        ? HolidayPhrases.check(question, u.frame(), today, model, scope)
                        : null;
        return wrong == null ? merged : wrong;
    }

    private static ParseOutcome.@Nullable Clarify unsupported(
            Mentions m, @Nullable QuestionFrame previous, SemanticModel model, Scope scope) {
        // 新话题未提及指标时，不能拿上一轮的指标判断计量要求。
        if ((previous == null && m.metrics().isEmpty()) || m.said().metrics().isEmpty()) {
            return null;
        }
        return Unsupported.find(asked(m, previous), model, scope);
    }

    /** The message with what the answer would take over from the previous one. */
    private static Unsupported.Asked asked(Mentions m, @Nullable QuestionFrame previous) {
        Unsupported.Asked a = m.said();
        if (previous == null) {
            return a;
        }
        return new Unsupported.Asked(
                a.question(),
                a.plain(),
                a.unread(),
                a.hits(),
                a.metrics(),
                a.conditions(),
                a.range() != null ? a.range() : TimePhrases.Range.of(previous),
                a.compare() != null ? a.compare() : previous.compare(),
                a.calc(),
                a.lists() || !previous.dimensions().isEmpty() || previous.grain() != null,
                true,
                a.today());
    }

    /** 只取去掉已识别时间、维度和过滤条件后唯一且连续的中文业务片段。 */
    @Nullable String vectorSpan(
            String question, SemanticModel model, Scope scope, boolean conversion) {
        if (!(recognize(question, model, scope, Turn.NEW) instanceof Mentions m)
                || !m.metrics().isEmpty()
                || m.top() != null
                || m.said().compare() != null
                || m.said().calc().calc() != null
                        && !(conversion && QuestionFrame.SHARE.equals(m.said().calc().calc()))
                || !m.said().conditions().excluded().isEmpty()
                || m.said().conditions().limit() != null) {
            return null;
        }
        String unread = m.said().unread();
        if (conversion && question.endsWith("比例") && unread.endsWith("  ")) {
            unread = unread.substring(0, unread.length() - 2) + "比例";
        }
        Matcher matcher = VECTOR_WORDS.matcher(unread);
        if (!matcher.find()) {
            return null;
        }
        String span = matcher.group();
        if (matcher.find()
                || span.length() > 32
                || !question.contains(span)
                || question.indexOf(span) != question.lastIndexOf(span)) {
            return null;
        }
        return canReplaceHint(question, span, model, scope, conversion) ? span : null;
    }

    /**
     * 缺少指标的问题里已经说清的条件。
     *
     * @param dimensions 分组、筛选和排除用到的维度，不含要求去掉的维度
     * @param unread 是否还有没读懂的话，可能在描述指标
     */
    public record Needs(Set<String> dimensions, boolean unread) {
        public Needs {
            dimensions = java.util.Collections.unmodifiableSet(new LinkedHashSet<>(dimensions));
        }
    }

    /** 问题已经说了指标，或维度有歧义需要先澄清时返回 null。 */
    public @Nullable Needs needs(String question, SemanticModel model, Scope scope) {
        if (!(recognize(question, model, scope, Turn.NEW) instanceof Mentions m)
                || !m.metrics().isEmpty()) {
            return null;
        }
        Set<String> dimensions = new LinkedHashSet<>(m.dims());
        dimensions.addAll(m.filters().keySet());
        dimensions.addAll(m.said().conditions().excluded().keySet());
        return new Needs(dimensions, Leftover.anything(m.said().unread()));
    }

    private static final Pattern VECTOR_WORDS = Pattern.compile("[\\p{IsHan}]{3,}");

    /** 只允许把唯一未识别的指标词交给用户改选，时间、分组和筛选留在原处。 */
    public @Nullable String unknownMeasure(String question, SemanticModel model, Scope scope) {
        return recognize(question, model, scope, Turn.NEW) instanceof Mentions m
                ? SpokenScope.unknownMeasure(question, m)
                : null;
    }

    /** 业务词仅可替换尚未识别的片段，不能覆盖时间、维度或筛选，也不能丢掉词后的限制。 */
    boolean canReplaceHint(
            String question, String span, SemanticModel model, Scope scope, boolean conversion) {
        if (!(recognize(question, model, scope, Turn.NEW) instanceof Mentions m)
                || !m.metrics().isEmpty()) {
            return false;
        }
        int start = question.indexOf(span);
        String unread = m.said().unread();
        // 访客与付款动作都明确时，比例属于转化指标本身。只允许恢复计算解析器遮掉的比率词。
        String expected = conversion ? Calculations.read(span, span).rest() : span;
        if (start < 0
                || !unread.regionMatches(true, start, expected, 0, span.length())
                || conversion
                        && m.said().hits().stream().anyMatch(h -> span.contains(h.matchedText()))) {
            return false;
        }
        StringBuilder rest = new StringBuilder(unread);
        Conditions.blank(rest, start, start + span.length());
        return Leftover.words(rest.toString()).isEmpty();
    }

    /** 核验模型补全保留了本地识别的条件，并带回查询协议无法表达的截止周期。 */
    @Nullable QuestionFrame checkedCompletion(
            String question, SemanticModel model, Scope scope, QuestionFrame actual) {
        if (!(recognize(question, model, scope, Turn.NEW) instanceof Mentions m)) {
            return null;
        }
        Integer top = m.top();
        boolean matches =
                (m.metrics().isEmpty() || m.metrics().equals(actual.metrics()))
                        && actual.dimensions().equals(m.dims())
                        && actual.filters().equals(m.filters())
                        && actual.extra().equals(m.extra())
                        && actual.thresholds().equals(m.said().conditions().thresholds())
                        && java.util.Objects.equals(
                                TimePhrases.grain(m.said().plain(), m.range(), m.said().hits()),
                                actual.grain())
                        && java.util.Objects.equals(top, actual.top())
                        && (top == null || m.ascending() == actual.ascending())
                        && java.util.Objects.equals(m.said().conditions().rankedBy(), actual.by())
                        && Unsupported.stated(m.said(), actual, model, scope);
        return matches ? actual.extended(actual.extra().withCutoff(m.range())) : null;
    }

    /** Recognizes the parts of a question without the verified-query shortcut or any context. */
    public ParseOutcome frame(String question, SemanticModel model, Scope scope) {
        Object recognized = recognize(question, model, scope, Turn.NEW);
        if (recognized instanceof ParseOutcome.Clarify c) {
            return c;
        }
        Mentions m = (Mentions) recognized;
        ParseOutcome.Clarify unsupported = unsupported(m, null, model, scope);
        return unsupported != null ? unsupported : newQuestion(question, m, model, scope);
    }

    /** Refuses a frame that asks for more than an analysis plan can take over. */
    public static void checkPlan(QuestionFrame frame) {
        Unsupported.inPlan(frame);
    }

    /** Whether the words alone mark a follow-up; such a message never reaches a verified query. */
    public static boolean wordedAsFollowUp(String question) {
        return FOLLOW_UP.matcher(question).find();
    }

    /** 说法像追问，又没有写明时间。上一轮没有结果时，这样的问题缺少条件。 */
    public static boolean incomplete(String question, Day today) {
        return (wordedAsFollowUp(question) || PARTIAL.matcher(question).find())
                && TimePhrases.range(question, today) == null;
    }

    /** A follow-up starts or ends like one, or names conditions but no metric. */
    static boolean isFollowUp(String question, boolean namesMetric, boolean saysAnything) {
        if (wordedAsFollowUp(question)) {
            return true;
        }
        return !namesMetric && saysAnything;
    }

    private static boolean isFollowUp(String question, Mentions m) {
        Ratio ratio = m.said().calc().ratio();
        return ratio != null && ratio.goesOn()
                || isFollowUp(question, !m.metrics().isEmpty(), m.saysAnything());
    }

    private @Nullable ParseOutcome verified(String question, SemanticModel model, Scope scope) {
        String hash = SemanticModelLoader.questionHash(question);
        for (VerifiedQuery vq : model.verifiedQueries(scope.tenant())) {
            if (vq.status() == VerifiedQueryStatus.ACTIVE && vq.questionHash().equals(hash)) {
                var query = queryParser.parse(vq.query());
                QuestionFrame frame =
                        QuestionFrame.fromQuery(query, List.of("命中已验证查询「" + vq.question() + "」"));
                return new ParseOutcome.Understood(query, frame, "verified:" + vq.id());
            }
        }
        return null;
    }

    // ------------------------------------------------------------------ recognition

    /** 行条件和输出可能重复提及同一个指标，只有已核实的指标和对应操作的语法能解释余词。 */
    boolean unresolved(
            String question,
            SemanticModel model,
            Scope scope,
            Turn turn,
            QuestionFrame frame,
            List<Metric> metrics) {
        if (!(recognize(question, model, scope, turn) instanceof Mentions m)) {
            return true;
        }
        var grammar = Vocabulary.of("discourse");
        return MetricRequirements.unmet(m.said(), model, frame.metrics()).stream()
                .map(Leftover.Word::text)
                .filter(word -> !grammar.is("command.context", word))
                .filter(word -> turn.previous() == null || !grammar.is("command.edit", word))
                .filter(word -> frame.extra().rows().isEmpty() || !grammar.is("command.row", word))
                .filter(word -> !QuestionFrame.RATIO.equals(frame.calc()) || !word.equals("比率"))
                .anyMatch(word -> metrics.stream().noneMatch(metric -> named(metric, word)));
    }

    static boolean named(Metric metric, String raw) {
        return metric.name().equalsIgnoreCase(raw)
                || metric.synonyms().stream().anyMatch(raw::equalsIgnoreCase);
    }

    /** 先试「逐条列出」和「对单条记录的条件」两种理解，只有指标所在的表支持时才采用。不成立时按原文重新识别，这些词会作为未识别内容向用户确认。 */
    private Object recognize(String question, SemanticModel model, Scope scope, Turn turn) {
        List<RecordTable> tables = RecordTable.of(model, scope);
        List<String> dimensions =
                search.mentions(model, question, scope).stream()
                        .filter(h -> h.kind() == SemanticSearch.Kind.DIMENSION)
                        .map(Hit::matchedText)
                        .toList();
        List<Reading> readings = new ArrayList<>();
        boolean detail = RecordWords.detail(question, tables);
        for (RowConditions r : RowConditions.find(question, tables, dimensions)) {
            if (detail) {
                readings.add(new Reading(question, r.text(), r, true, tables));
            }
            readings.add(new Reading(question, r.text(), r, false, tables));
        }
        if (detail) {
            readings.add(new Reading(question, question, null, true, tables));
        }
        for (Reading r : readings) {
            if (recognize(r, model, scope, turn) instanceof Mentions m) {
                Mentions fit = fitted(m, r, model, scope, turn);
                if (fit != null) {
                    return fit;
                }
            }
        }
        Object plain =
                recognize(new Reading(question, question, null, false, tables), model, scope, turn);
        ParseOutcome.Clarify kept =
                detail ? RecordWords.unlisted(question, plain, tables, model) : null;
        return kept != null ? kept : plain;
    }

    /**
     * 对问题的一种理解。
     *
     * @param text 去掉单条记录条件后的问题，与原文等长
     * @param detail 是否逐条列出
     */
    private record Reading(
            String question,
            String text,
            @Nullable RowConditions rows,
            boolean detail,
            List<RecordTable> tables) {

        /** 要解析的文字。逐条列出时，「明细」等词已经识别，换成等长的空格。 */
        String asked() {
            return detail
                    ? RecordWords.DETAIL
                            .matcher(text)
                            .replaceAll(m -> " ".repeat(m.group().length()))
                    : text;
        }
    }

    /** 指标不在同一张明细表，或者这种理解与其他条件冲突时返回 null。 */
    private static @Nullable Mentions fitted(
            Mentions m, Reading r, SemanticModel model, Scope scope, Turn turn) {
        List<String> metrics = m.said().metrics();
        QuestionFrame previous = turn.previous();
        Extra extra = m.extra();
        RowConditions rows = r.rows();
        if (rows != null) {
            boolean lists =
                    m.said().lists()
                            || m.metrics().isEmpty()
                                    && previous != null
                                    && (!previous.dimensions().isEmpty()
                                            || previous.grain() != null);
            // 「运费超过2500且运单数少于15的客户」两个条件说的都是客户的合计。
            if (m.said().conditions().limit() != null || !rows.fits(metrics, lists, model)) {
                return null;
            }
            extra = extra.withRows(rows.limits());
        }
        if (r.detail()) {
            Unsupported.Asked a = m.said();
            var table = r.tables().stream().filter(t -> t.holds(metrics, model)).findFirst();
            if (table.isEmpty()
                    || metrics.size() != 1
                    || a.lists()
                    || a.compare() != null
                    || a.calc().calc() != null
                    || a.conditions().limit() != null
                    || extra.streak() != null) {
                return null;
            }
            Extra.Detail detail = table.get().detail(metrics, model, scope);
            if (detail == null) {
                return null;
            }
            extra = extra.withDetail(detail);
        }
        return m.with(extra);
    }

    /** 问题里认出的名称，包括「各类设备」这样的分组和「有多少订单」这样的计数。 */
    private List<Hit> found(Reading reading, SemanticModel model, Scope scope) {
        String question = reading.asked();
        List<Hit> named =
                ObjectNouns.kinds(
                        question,
                        ObjectNouns.groupAliases(
                                question, search.mentions(model, question, scope), model, scope),
                        model,
                        scope);
        return RecordWords.narrowed(
                RecordWords.counted(question, named, model, scope, reading.detail()), model);
    }

    /** The mentions of a message, or a clarification when a word means several things. */
    private Object recognize(Reading reading, SemanticModel model, Scope scope, Turn turn) {
        String question = reading.asked();
        List<Hit> found = found(reading, model, scope);
        found = MetricRequirements.expenses(question, found, model, scope, search);
        found = MetricChoices.metrics(found, model, scope, turn);
        ParseOutcome.Clarify several = MetricChoices.severalMetrics(question, found, model, scope);
        if (several != null) {
            return several;
        }
        found = MetricRequirements.resolveAmounts(question, found, model, scope, search);
        var resolved = DimensionResolver.resolve(question, found, model, scope, turn);
        if (resolved.clarification() != null) {
            return resolved.clarification();
        }
        QuestionFrame context = turn.previous();
        Day day = Day.of(today, scope);
        Named named = named(question, resolved.hits(), context, day, model, scope);
        List<Hit> hits = named.hits();
        Calculations.Said calc = named.calc();
        Ratio ratio = calc.ratio();
        List<String> asked = named.asked(context);
        HolidayPhrases.Kind days = HolidayPhrases.kind(calc.rest(), day);
        String plain = days.rest();
        String timeless = TimePhrases.without(plain, day);
        Conditions conditions =
                Conditions.read(
                        question,
                        timeless,
                        hits,
                        asked,
                        calc.after(context == null ? null : context.calc()),
                        ratio,
                        model,
                        scope);
        String rest = conditions.rest().toLowerCase(Locale.ROOT);
        Picked picked = Picked.of(question, rest, hits);
        var filters = picked.filters();
        var dims = picked.dims();
        // A dimension that only appears as the parent of a filtered value is a filter, not a group.
        boolean groupHint = GROUP_HINT.matcher(question).find();
        if (!groupHint) {
            dims.removeAll(filters.keySet());
        } else {
            dims.removeIf(
                    k -> filters.containsKey(k) && GroupingTerms.onlyFilter(question, k, model));
        }
        dims.removeAll(
                ObjectNouns.modifiers(
                        question,
                        hits,
                        model,
                        conditions.limit() != null || named.streak() != null));
        dims.removeAll(ObjectNouns.owners(question, hits, asked, model));
        // 「华东和华南对比」要分开看，不能加在一起。
        if (SIDE_BY_SIDE.matcher(rest).find() && TimePhrases.compare(plain, null, day) == null) {
            filters.keySet().stream().filter(d -> filters.get(d).size() > 1).forEach(dims::add);
        }
        Compound.Or or =
                Compound.or(
                        question,
                        filters,
                        hits,
                        conditions.limit() != null
                                || reading.rows() != null
                                || !conditions.excluded().isEmpty());
        // 「低于10万或超过100万」由数值条件的提示给出可以改问的说法。
        String unclear = conditions.unclear();
        if (or == Compound.Or.UNCLEAR && (unclear == null || !unclear.contains("或"))) {
            return new ParseOutcome.Clarify(
                    "「或」只能连接同一类取值，或者两个不同维度的取值。请拆成几个问题分别提问，或换个说法。",
                    "replace",
                    reading.question(),
                    List.of());
        }
        // 「前三季度」是时间，不是排名。
        Ranking ranking = Ranking.of(timeless).by(conditions.rank());
        if (ratio != null) {
            calc = calc.dividing(ratio.ranked(ranking.at(), question, hits));
        }
        TimePhrases.Range range = TimePhrases.range(plain, day);
        boolean trend = TimePhrases.grain(plain, null, hits) != null;
        return new Mentions(
                new Unsupported.Asked(
                        reading.question(),
                        plain,
                        unread(
                                question,
                                Ranking.unranked(without(conditions.rest(), found, null)),
                                hits,
                                asked,
                                reading,
                                model),
                        hits,
                        asked,
                        conditions,
                        range,
                        TimePhrases.compare(plain, range, day),
                        calc,
                        !dims.isEmpty() || trend,
                        false,
                        day),
                ratio != null
                        ? ratio.metrics()
                        : Ranking.first(
                                picked.metrics(),
                                hits,
                                question.toLowerCase(Locale.ROOT),
                                ranking.at()),
                filters,
                List.copyOf(dims),
                picked.dropFilters(),
                picked.dropDims(),
                groupHint,
                range,
                ranking.top(),
                ranking.ascending(),
                NO_COMPARE.matcher(question).find(),
                NO_TOP.matcher(question).find(),
                NO_LIMIT.matcher(question).find(),
                trend || TimePhrases.compare(plain, null, day) != null,
                new Extra(
                        or == Compound.Or.EITHER,
                        List.of(),
                        named.streak(),
                        null,
                        days.kind(),
                        trend ? sorted(plain, rest) : null));
    }

    /** 「哪天GMV最高」列出每一天，最高的在前。「11月GMV趋势」要按时间看。 */
    private static @Nullable String sorted(String plain, String rest) {
        // 「不排名」里也有「排名」两个字。
        String said = NO_TOP.matcher(rest).replaceAll(" ");
        return TREND.matcher(plain).find() ? null : Ranking.end(said);
    }

    /** The names in a question, and what it calculates from the metrics among them. */
    private record Named(List<Hit> hits, Calculations.Said calc, Extra.@Nullable Streak streak) {
        /** The metrics it is about: those it names, else those of the previous answer. */
        List<String> asked(@Nullable QuestionFrame context) {
            Ratio ratio = calc.ratio();
            if (ratio != null) {
                return ratio.metrics();
            }
            List<String> own =
                    hits.stream()
                            .filter(h -> h.kind() == SemanticSearch.Kind.METRIC)
                            .map(Hit::key)
                            .toList();
            return own.isEmpty() && context != null ? context.metrics() : own;
        }
    }

    private static Named named(
            String question,
            List<Hit> hits,
            @Nullable QuestionFrame context,
            Day day,
            SemanticModel model,
            Scope scope) {
        String plain = without(question, hits, SemanticSearch.Kind.METRIC);
        Ratio ratio = Ratio.find(question, plain, hits, context, day);
        UnitDivision unit =
                ratio == null ? UnitDivision.find(question, plain, hits, model, scope) : null;
        if (unit != null) {
            hits = unit.hits();
            ratio = unit.ratio();
        }
        if (ratio != null) {
            // 已发布的同公式指标口径经过确认，优先于临时计算。
            List<Hit> published = ratio.published(question, hits, model, scope);
            if (published != null) {
                return named(question, published, context, day, model, scope);
            }
            Calculations.Said said = calculation(ratio.rest(), day);
            if (said.calc() == null && !said.none()) {
                return new Named(hits, said.dividing(ratio), null);
            }
        }
        Compound compound = Compound.read(plain);
        return new Named(hits, calculation(compound.rest(), day), compound.streak());
    }

    /** 「平均每天」「占比」不是趋势，也不是对比，先认出来再看时间。 */
    private static Calculations.Said calculation(String plain, Day day) {
        String said = TimePhrases.compared(plain, day);
        return Calculations.read(said, TimePhrases.without(said, day));
    }

    /** 问题里说到的指标、筛选和分组，以及要求去掉的筛选和分组。 */
    private record Picked(
            Set<String> metrics,
            Map<String, List<String>> filters,
            Set<String> dims,
            Set<String> dropFilters,
            Set<String> dropDims) {
        static Picked of(String question, String rest, List<Hit> hits) {
            Set<String> metrics = new LinkedHashSet<>();
            Map<String, List<String>> filters = new LinkedHashMap<>();
            Set<String> dims = new LinkedHashSet<>();
            Set<String> dropFilters = new LinkedHashSet<>();
            Set<String> dropDims = new LinkedHashSet<>();
            for (Hit h : hits) {
                String quoted = Pattern.quote(h.matchedText());
                switch (h.kind()) {
                    case METRIC -> metrics.add(h.key());
                    case DIMENSION_VALUE -> {
                        if (!rest.contains(h.matchedText().toLowerCase(Locale.ROOT))) {
                            continue;
                        }
                        if (Pattern.compile("(去掉|去除)" + quoted).matcher(question).find()) {
                            dropFilters.add(h.key());
                            continue;
                        }
                        List<String> values =
                                filters.computeIfAbsent(h.key(), k -> new ArrayList<>());
                        if (!values.contains(h.value())) {
                            values.add(h.value());
                        }
                    }
                    default -> {
                        if (!rest.contains(h.matchedText().toLowerCase(Locale.ROOT))) {
                            continue;
                        }
                        if (GroupingTerms.excluded(question, h.matchedText())
                                || Pattern.compile("不看" + quoted).matcher(question).find()) {
                            dropDims.add(h.key());
                        } else if (Pattern.compile(DROP_FILTER + quoted + "|" + quoted + "不限")
                                .matcher(question)
                                .find()) {
                            dropFilters.add(h.key());
                        } else {
                            dims.add(h.key());
                        }
                    }
                }
            }
            return new Picked(metrics, filters, dims, dropFilters, dropDims);
        }
    }

    /** 没有识别的文字，去掉了只重复已知内容的词。 */
    private static String unread(
            String question,
            String rest,
            List<Hit> hits,
            List<String> metrics,
            Reading reading,
            SemanticModel model) {
        String left = RecordWords.neutral(question, rest, metrics, reading.tables(), model);
        left = MetricRequirements.connectors(question, left, hits);
        return ObjectNouns.qualified(
                question, ObjectNouns.repeated(question, left, hits, model), hits, model);
    }

    /** The text with the names of a kind, or of every kind, replaced by spaces. */
    static String without(String text, List<Hit> hits, SemanticSearch.@Nullable Kind kind) {
        String s = text.toLowerCase(Locale.ROOT);
        StringBuilder out = new StringBuilder(text);
        for (Hit h : hits) {
            String word = h.matchedText().toLowerCase(Locale.ROOT);
            for (int i = kind == null || h.kind() == kind ? s.indexOf(word) : -1;
                    i >= 0;
                    i = s.indexOf(word, i + word.length())) {
                Conditions.blank(out, i, i + word.length());
            }
        }
        return out.toString();
    }

    // ------------------------------------------------------------------ new questions

    private ParseOutcome newQuestion(
            String question, Mentions m, SemanticModel model, Scope scope) {
        if (m.metrics().isEmpty()) {
            return clarifyNoMetric(question, model, scope);
        }
        Unsupported.Asked said = m.said();
        TimePhrases.Range range = m.range();
        Integer top = m.top();
        boolean asc = m.ascending();
        // 「排名前10%」已经当作条件，不再另外排名。
        String q = said.conditions().rest().toLowerCase(Locale.ROOT);
        String end = Ranking.end(q);
        if (top == null && !m.dims().isEmpty() && end != null) {
            top = Ranking.DEFAULT;
            asc = Extra.LOWEST.equals(end);
        }
        QuestionFrame frame =
                new QuestionFrame(
                        m.metrics(),
                        m.dims(),
                        m.filters(),
                        said.conditions().excluded(),
                        said.lists() ? said.conditions().thresholds() : List.of(),
                        range == null ? null : range.dates(),
                        range == null ? null : range.relative(),
                        range == null ? null : range.n(),
                        TimePhrases.grain(said.plain(), range, said.hits()),
                        m.noCompare() ? null : said.compare(),
                        said.calc().calc(),
                        top,
                        asc,
                        said.conditions().rankedBy(),
                        List.of(),
                        m.extra().withCutoff(range));
        ParseOutcome settled = ExtraRules.settle(question, m.extra(), frame, said, model, scope);
        if (end != null
                && settled instanceof ParseOutcome.Understood
                && ExtraRules.single(question, frame)) {
            return ExtraRules.ungrouped(question, end, frame, model, scope);
        }
        if (!(settled instanceof ParseOutcome.Understood extended)) {
            return settled;
        }
        frame = extended.frame();
        ParseOutcome.Clarify wrong = HolidayPhrases.check(question, frame, today, model, scope);
        if (wrong == null) {
            wrong = check(question, frame, said, model, scope);
        }
        if (wrong != null) {
            return wrong;
        }
        frame = frame.withUnderstood(FrameText.understood(frame, model));
        return new ParseOutcome.Understood(frame.toQuery(), frame, "rule");
    }

    /** What the frame cannot calculate or rank by, as a question back; null when it is fine. */
    static ParseOutcome.@Nullable Clarify check(
            String question,
            QuestionFrame frame,
            Unsupported.Asked said,
            SemanticModel model,
            Scope scope) {
        if (SpokenClauses.paired(question)) {
            return new ParseOutcome.Clarify(
                    "请确认两组条件分别对应哪些字段，需要保留每组内的配对。", "revise", question, List.of());
        }
        if (QuestionFrame.SHARE.equals(frame.calc()) && SpokenScope.withinEachGroup(question)) {
            return new ParseOutcome.Clarify(
                    "请确认每组内部的分子和分母，不能用所有组的合计作分母。", "revise", question, List.of());
        }
        return said.conditions().measure() != null && frame.by() == null
                ? ChangeRank.direction(question, frame, model)
                : Calculations.check(question, frame, said.calc(), model, scope);
    }

    // ------------------------------------------------------------------ clarifications

    static ParseOutcome.Clarify clarifyNoMetric(String question, SemanticModel model, Scope scope) {
        List<ParseOutcome.Clarify.Option> options =
                model.metrics().stream()
                        .filter(m -> SemanticSearch.queryable(model, m, scope))
                        .limit(4)
                        .map(m -> new ParseOutcome.Clarify.Option(m.name(), m.name()))
                        .toList();
        if (options.isEmpty()) {
            throw new io.staffos.common.BiException(
                    io.staffos.common.ErrorCode.INVALID_QUERY, "当前范围暂无可用指标，请切换数据集，或联系数据管理员配置指标");
        }
        return new ParseOutcome.Clarify(
                SpokenScope.missingMeasure(question), "append", question.strip(), options);
    }
}
