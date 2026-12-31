package io.staffos.agent.nlq;

import io.staffos.common.BiException;
import io.staffos.common.Scope;
import io.staffos.language.Vocabulary;
import io.staffos.query.QueryService;
import io.staffos.query.protocol.SemanticQuery;
import io.staffos.semantic.model.Dataset;
import io.staffos.semantic.model.Dimension;
import io.staffos.semantic.model.Metric;
import io.staffos.semantic.model.MetricCaliber;
import io.staffos.semantic.model.SemanticModel;
import io.staffos.semantic.service.SemanticSearch;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;

/**
 * 确定性语义意图证据验证与安全编译器。
 *
 * <p>消费大模型输出的 {@link SemanticIntent}，执行租户权限隔离、目录绑定核验、授权实体值核对、 单位量纲换算、时间防幻觉、跨事实共享维度安全检查、冲突检测与 SQL
 * 试编译，确保只有完全可证明安全的查询才能进入执行。
 */
final class SemanticIntentVerifier {
    private static final int MAX_METRICS = 5;
    private static final int SENSITIVE_LEVEL = 2;
    private static final Set<String> RELATIVE_RANGES =
            Set.of(
                    "today",
                    "yesterday",
                    "this_week",
                    "last_week",
                    "this_month",
                    "last_month",
                    "this_quarter",
                    "last_quarter",
                    "this_year",
                    "last_year",
                    "last_n_days",
                    "last_n_weeks",
                    "last_n_months",
                    "last_n_quarters",
                    "last_n_years");
    private static final Set<String> GRAINS = Set.of("day", "week", "month", "quarter", "year");
    private static final Set<String> COMPARES = Set.of("dod", "wow", "mom", "yoy", "pop");
    private static final Set<String> DAY_KINDS = Set.of("workday", "weekend", "holiday");
    private static final Set<String> HAVING_OPS = Set.of("gt", "gte", "lt", "lte", "eq");
    private static final List<String> SQL_KEYWORDS =
            List.of("select ", " from ", " where ", " union ", " drop ");
    private static final Pattern ISO_OR_YEAR =
            Pattern.compile("(?i)(?:20[0-9]{2}(?:[-/年.]|[0-9]{0,2})|[0-9]{1,2}月[0-9]{0,2}[日号]?)");
    private static final Vocabulary TIME_WORDS = Vocabulary.of("time");
    private static final Pattern PERIOD_CUE =
            Pattern.compile(
                    "(?iu)" + TIME_WORDS.rxGroup("period") + "|" + TIME_WORDS.rxGroup("rolling"));
    private static final Pattern GRAIN_CUE =
            Pattern.compile(
                    "(?iu)" + TIME_WORDS.rxGroup("grain") + "|趋势|走势|曲线|(?:trend|over\\s+time)");
    private static final Pattern MONTH_CUE = monthCuePattern();

    private SemanticIntentVerifier() {}

    /** 可反馈给模型进行单次修正的绑定/验证错误。 */
    static final class VerificationException extends RuntimeException {
        VerificationException(String message) {
            super(message);
        }
    }

    record TargetDatasets(List<Dataset> datasets, boolean crossFact) {}

    private record ResolvedTimeIntent(
            @Nullable Dates dates,
            @Nullable String relative,
            @Nullable Integer n,
            @Nullable String grain,
            @Nullable String compare,
            @Nullable String days,
            @Nullable String cutoffPeriod) {}

    static ParseOutcome verify(
            String question,
            SemanticIntent intent,
            SemanticModel all,
            Scope scope,
            Turn turn,
            QueryService queries) {
        SemanticModel model = all.forTenant(scope.tenant());
        if (intent.status() != SemanticIntent.Status.EXECUTABLE) {
            return buildClarification(question, intent, model, scope);
        }
        SemanticIntent.QuerySpec spec = requireSpec(intent);
        if (spec.detail()) {
            throw new VerificationException("当前结构化语义查询不支持 detail=true 逐条明细模式");
        }
        List<Metric> boundMetrics = resolveMetrics(spec.metrics(), model, scope);
        List<String> metricKeys = boundMetrics.stream().map(Metric::key).toList();
        TargetDatasets target = resolveDatasets(spec.dataset(), boundMetrics, model, scope);
        List<String> dimKeys =
                resolveDimensions(spec.dimensions(), target.datasets(), model, scope);
        if (target.crossFact()) {
            verifyCrossFact(boundMetrics, target.datasets(), dimKeys, spec.time(), model);
        }
        IntentFilterBinder.BoundFilters boundFilters =
                IntentFilterBinder.bindAll(
                        question, spec, target, boundMetrics, model, scope, queries);
        if (boundFilters.ambiguity() != null) {
            return boundFilters.ambiguity();
        }
        boundFilters =
                IntentFilterBinder.inheritFollowUp(
                        question, boundFilters, turn, intent.followUp(), target, model, scope);
        ResolvedTimeIntent time =
                verifyTime(question, spec.time(), turn, intent.followUp(), scope, queries);
        DerivedPlan derivedPlan =
                verifyDerived(
                        spec.derived(), metricKeys, dimKeys, time, spec.orderBy(), spec.limit());
        String calc = derivedPlan.calc();
        List<Threshold> thresholds = verifyHaving(spec.having(), boundMetrics, dimKeys, time, calc);
        Extra.Streak streak = derivedPlan.streak();
        IntentFilterBinder.OrderPlan order =
                IntentFilterBinder.verifyOrder(
                        spec.orderBy(),
                        spec.limit(),
                        spec.derived(),
                        metricKeys,
                        dimKeys,
                        time.grain(),
                        time.compare(),
                        calc,
                        thresholds);
        QuestionFrame frame =
                assembleFrame(
                        metricKeys, dimKeys, boundFilters, thresholds, time, calc, streak, order);
        return compileAndWrap(
                question,
                frame,
                target.crossFact(),
                intent.followUp(),
                model,
                scope,
                turn,
                queries);
    }

    private static SemanticIntent.QuerySpec requireSpec(SemanticIntent intent) {
        SemanticIntent.QuerySpec spec = intent.query();
        if (spec == null || spec.metrics().isEmpty()) {
            throw new VerificationException("status 为 EXECUTABLE 时必须提供至少一个合法的 metrics 指标 key");
        }
        if (spec.metrics().size() > MAX_METRICS) {
            throw new VerificationException("单次查询最多支持 " + MAX_METRICS + " 个指标");
        }
        return spec;
    }

    private static QuestionFrame assembleFrame(
            List<String> metricKeys,
            List<String> dimKeys,
            IntentFilterBinder.BoundFilters boundFilters,
            List<Threshold> thresholds,
            ResolvedTimeIntent time,
            @Nullable String calc,
            Extra.@Nullable Streak streak,
            IntentFilterBinder.OrderPlan order) {
        Extra extra =
                new Extra(
                        boundFilters.either(),
                        boundFilters.rowLimits(),
                        streak,
                        null,
                        time.days(),
                        order.sorted(),
                        time.cutoffPeriod());
        return new QuestionFrame(
                metricKeys,
                dimKeys,
                boundFilters.filters(),
                boundFilters.excluded(),
                thresholds,
                time.dates(),
                time.relative(),
                time.n(),
                time.grain(),
                time.compare(),
                calc,
                order.top(),
                order.ascending(),
                order.by(),
                List.of(),
                extra);
    }

    private static ParseOutcome compileAndWrap(
            String question,
            QuestionFrame frame,
            boolean crossFact,
            boolean followUpFlag,
            SemanticModel model,
            Scope scope,
            Turn turn,
            QueryService queries) {
        SemanticQuery query = frame.toQuery();
        if (FilterConflict.impossible(query.filters())
                || FilterConflict.impossible(query.having())) {
            return new ParseOutcome.Clarify(FilterConflict.HINT, "revise", question, List.of());
        }
        try {
            var compiled = queries.compile(query, model, scope);
            if (crossFact && !compiled.masks().isEmpty()) {
                throw new VerificationException("跨事实查询不支持按脱敏维度对齐");
            }
        } catch (BiException ex) {
            if ("TIME_RANGE_REQUIRED".equals(ex.details().get("reason"))) {
                return new ParseOutcome.Clarify(ex.getMessage(), "revise", question, List.of());
            }
            throw new VerificationException("语义查询编译失败：" + ex.getMessage());
        }
        QuestionFrame restored = QuestionFrame.fromMap(frame.toMap());
        if (restored == null || !restored.toQuery().equals(query)) {
            throw new VerificationException("生成的查询包含追问帧无法完整还原的条件");
        }
        QuestionFrame prev = turn.previous();
        ParseOutcome.FollowUp followUp =
                prev != null && followUpFlag ? FollowUps.difference(prev, frame, model) : null;
        List<String> understood = new ArrayList<>(FrameText.understood(frame, model));
        understood.add(0, followUp != null ? "由模型解析追问" : "由模型解析为语义查询");
        return new ParseOutcome.Understood(
                query, frame.withUnderstood(understood), "model", followUp);
    }

    private static ParseOutcome.Clarify buildClarification(
            String question, SemanticIntent intent, SemanticModel model, Scope scope) {
        String text = sanitizeClarification(intent.clarification(), intent.reason());
        List<String> authorizedNames = authorizedCandidateNames(intent.candidates(), model, scope);
        if (!authorizedNames.isEmpty() && !authorizedNames.stream().allMatch(text::contains)) {
            text = text + " 可选参考：" + String.join("、", authorizedNames) + "。";
        }
        Unclear unclear =
                switch (intent.reason()) {
                    case AMBIGUOUS_METRIC, AMBIGUOUS_DIMENSION, AMBIGUOUS_VALUE -> Unclear.SEVERAL;
                    case MISSING_FIELD, UNSUPPORTED_JOIN, UNSUPPORTED_CALC -> Unclear.UNPUBLISHED;
                    default -> Unclear.MODEL;
                };
        return new ParseOutcome.Clarify(text, "revise", question, List.of()).because(unclear);
    }

    private static List<String> authorizedCandidateNames(
            List<String> candidates, SemanticModel model, Scope scope) {
        List<String> names = new ArrayList<>();
        for (String cand : candidates) {
            model.metric(cand)
                    .filter(m -> SemanticSearch.queryable(model, m, scope))
                    .map(Metric::name)
                    .ifPresent(name -> IntentFilterBinder.addUnique(names, name));
            model.metrics().stream()
                    .filter(m -> SemanticSearch.queryable(model, m, scope))
                    .filter(m -> m.name().equalsIgnoreCase(cand))
                    .map(Metric::name)
                    .forEach(name -> IntentFilterBinder.addUnique(names, name));
            model.dimension(cand)
                    .filter(d -> SemanticSearch.visible(model, d.domain(), scope))
                    .map(Dimension::name)
                    .ifPresent(name -> IntentFilterBinder.addUnique(names, name));
        }
        return names;
    }

    private static String sanitizeClarification(String raw, SemanticIntent.Reason reason) {
        String cleaned = raw == null ? "" : raw.strip().replaceAll("[\\r\\n]+", " ");
        if (cleaned.length() > 360) {
            cleaned = cleaned.substring(0, 360);
        }
        if (cleaned.isEmpty() || leaksSql(cleaned)) {
            return switch (reason) {
                case MISSING_FIELD -> "当前数据模型中不包含问题提到的字段或指标，请确认字段名称或切换数据集。";
                case AMBIGUOUS_METRIC -> "问题对应多个可选业务指标，请明确要统计的具体指标。";
                case AMBIGUOUS_DIMENSION -> "问题对应多个可选分组维度，请明确要按哪个维度统计。";
                case AMBIGUOUS_VALUE -> "筛选值对应多个候选取值，请提供更完整的名称。";
                case UNSUPPORTED_JOIN -> "当前数据模型无法按该对象跨表关联统计，请确认共同关联维度。";
                case MISSING_TIME -> "请明确要统计的时间范围。";
                case AMBIGUOUS_PERIOD -> "请明确对比周期（例如周环比、月环比或同比）。";
                default -> "请补充或明确要统计的指标、筛选条件或时间范围。";
            };
        }
        return cleaned;
    }

    private static List<Metric> resolveMetrics(
            List<String> rawMetrics, SemanticModel model, Scope scope) {
        List<Metric> bound = new ArrayList<>();
        for (String raw : rawMetrics) {
            Metric m = resolveMetric(raw, model, scope);
            if (!bound.contains(m)) {
                bound.add(m);
            }
        }
        return bound;
    }

    private static Metric resolveMetric(String raw, SemanticModel model, Scope scope) {
        var direct = model.metric(raw).filter(m -> SemanticSearch.queryable(model, m, scope));
        if (direct.isPresent()) {
            return direct.get();
        }
        List<Metric> byName =
                model.metrics().stream()
                        .filter(m -> SemanticSearch.queryable(model, m, scope))
                        .filter(m ->
                                m.name().equalsIgnoreCase(raw)
                                        || m.synonyms().stream()
                                                .anyMatch(s -> s.equalsIgnoreCase(raw)))
                        .toList();
        if (byName.size() == 1) {
            return byName.getFirst();
        }
        throw new VerificationException("未在当前授权目录中找到唯一指标: " + raw);
    }

    private static List<String> resolveDimensions(
            List<String> rawDims, List<Dataset> datasets, SemanticModel model, Scope scope) {
        List<String> keys = new ArrayList<>();
        for (String raw : rawDims) {
            Dimension d = resolveDimension(raw, datasets, model, scope);
            if (!keys.contains(d.key())) {
                keys.add(d.key());
            }
        }
        return keys;
    }

    static Dimension resolveDimension(
            String raw, List<Dataset> datasets, SemanticModel model, Scope scope) {
        var direct =
                model.dimension(raw).filter(d -> SemanticSearch.visible(model, d.domain(), scope));
        if (direct.isPresent() && boundOnAll(direct.get().key(), datasets, scope)) {
            return direct.get();
        }
        List<Dimension> byName =
                model.dimensions().stream()
                        .filter(d -> SemanticSearch.visible(model, d.domain(), scope))
                        .filter(d -> boundOnAll(d.key(), datasets, scope))
                        .filter(d ->
                                d.name().equalsIgnoreCase(raw)
                                        || d.synonyms().stream()
                                                .anyMatch(s -> s.equalsIgnoreCase(raw)))
                        .toList();
        if (byName.size() == 1) {
            return byName.getFirst();
        }
        throw new VerificationException("未在目标数据集中找到唯一授权维度: " + raw);
    }

    private static boolean boundOnAll(String dimKey, List<Dataset> datasets, Scope scope) {
        for (Dataset ds : datasets) {
            var field = ds.fieldForDimension(dimKey).orElse(null);
            if (field == null || field.sensitivity() > scope.clearance()) {
                return false;
            }
        }
        return !datasets.isEmpty();
    }

    private static TargetDatasets resolveDatasets(
            @Nullable String explicitDataset,
            List<Metric> metrics,
            SemanticModel model,
            Scope scope) {
        if (explicitDataset != null) {
            Dataset ds =
                    model.dataset(explicitDataset)
                            .filter(d -> SemanticSearch.visible(model, d.domain(), scope))
                            .orElseThrow(() ->
                                    new VerificationException("数据集不存在或无权限: " + explicitDataset));
            if (metrics.stream().allMatch(m -> model.datasetsOf(m.key()).contains(ds.key()))) {
                return new TargetDatasets(List.of(ds), false);
            }
        }
        Set<String> common = commonDatasets(metrics, model, scope);
        if (!common.isEmpty()) {
            return new TargetDatasets(
                    List.of(model.dataset(common.iterator().next()).orElseThrow()), false);
        }
        List<Dataset> involved = involvedDatasets(metrics, model, scope);
        return new TargetDatasets(involved, involved.size() > 1);
    }

    private static Set<String> commonDatasets(
            List<Metric> metrics, SemanticModel model, Scope scope) {
        Set<String> common = null;
        for (Metric m : metrics) {
            Set<String> dsKeys =
                    model.datasetsOf(m.key()).stream()
                            .filter(k ->
                                    model.dataset(k)
                                            .filter(d ->
                                                    SemanticSearch.visible(
                                                            model, d.domain(), scope))
                                            .isPresent())
                            .collect(Collectors.toCollection(LinkedHashSet::new));
            if (dsKeys.isEmpty()) {
                throw new VerificationException("指标缺少可见数据集: " + m.key());
            }
            if (common == null) {
                common = dsKeys;
            } else {
                common.retainAll(dsKeys);
            }
        }
        return common == null ? Set.of() : common;
    }

    private static List<Dataset> involvedDatasets(
            List<Metric> metrics, SemanticModel model, Scope scope) {
        List<Dataset> involved = new ArrayList<>();
        for (Metric m : metrics) {
            MetricCaliber c = IntentCatalogContext.defaultCaliber(model, m);
            Dataset ds =
                    c != null && c.dataset() != null
                            ? model.dataset(c.dataset()).orElse(null)
                            : model.datasetsOf(m.key()).stream()
                                    .findFirst()
                                    .flatMap(model::dataset)
                                    .orElse(null);
            if (ds == null || !SemanticSearch.visible(model, ds.domain(), scope)) {
                throw new VerificationException("指标缺少可用来源数据集: " + m.key());
            }
            if (!involved.contains(ds)) {
                involved.add(ds);
            }
        }
        return List.copyOf(involved);
    }

    private static void verifyCrossFact(
            List<Metric> metrics,
            List<Dataset> datasets,
            List<String> dimKeys,
            SemanticIntent.@Nullable TimeIntent time,
            SemanticModel model) {
        if (dimKeys.isEmpty() && (time == null || time.grain() == null)) {
            throw new VerificationException("跨数据集并排查询必须指定共同分组维度或时间粒度");
        }
        Dataset first = datasets.getFirst();
        for (Dataset ds : datasets) {
            if (!ds.dataSource().equals(first.dataSource())
                    || !ds.domain().equals(first.domain())) {
                throw new VerificationException("跨数据集查询仅支持同一数据源与业务域下的事实表");
            }
        }
        for (Metric m : metrics) {
            MetricCaliber c = IntentCatalogContext.defaultCaliber(model, m);
            Dataset ds =
                    c == null || c.dataset() == null
                            ? null
                            : model.dataset(c.dataset()).orElse(null);
            if (ds == null || !IntentCatalogContext.isCrossFactEligibleMetric(model, ds, m)) {
                throw new VerificationException("跨数据集查询仅支持无额外内置条件的可加求和指标: " + m.key());
            }
        }
        verifySharedDimensions(dimKeys, datasets);
    }

    private static void verifySharedDimensions(List<String> dimKeys, List<Dataset> datasets) {
        for (String dimKey : dimKeys) {
            String expectedType = null;
            for (Dataset ds : datasets) {
                long matches =
                        ds.fields().stream().filter(f -> dimKey.equals(f.dimension())).count();
                var field = ds.fieldForDimension(dimKey).orElse(null);
                if (matches != 1 || field == null || field.sensitivity() >= SENSITIVE_LEVEL) {
                    throw new VerificationException("维度 " + dimKey + " 不是所有目标数据集共享的非敏感维度，无法跨表对齐");
                }
                String actualType = Objects.toString(field.dataType(), "");
                if (expectedType == null) {
                    expectedType = actualType;
                } else if (!expectedType.equals(actualType)) {
                    throw new VerificationException("共享维度 " + dimKey + " 在不同数据集中的数据类型不一致");
                }
            }
        }
    }

    private record TimeRangeValues(
            @Nullable Dates dates, @Nullable String relative, @Nullable Integer n) {}

    private static ResolvedTimeIntent verifyTime(
            String question,
            SemanticIntent.@Nullable TimeIntent time,
            Turn turn,
            boolean followUp,
            Scope scope,
            QueryService queries) {
        Day day = Day.of(queries, scope);
        boolean mentionedTime = hasTimeCue(question, day);
        if (time == null) {
            return inheritPreviousTime(turn.previous(), followUp, mentionedTime);
        }
        TimeRangeValues range = parseTimeRange(time, turn, followUp, mentionedTime);
        String grain = validatedEnum(time.grain(), GRAINS, "不支持的时间粒度: ");
        if (grain != null && !hasGrainCue(question, day)) {
            QuestionFrame prev = turn.previous();
            if (!followUp || prev == null || !grain.equals(prev.grain())) {
                throw new VerificationException("原问题未要求按时间粒度分期或看趋势，请省略 time.grain");
            }
        }
        String compare = validatedEnum(time.compare(), COMPARES, "不支持的对比方式: ");
        String days = validatedEnum(time.days(), DAY_KINDS, "不支持的日历类型: ");
        String cutoff = resolveCutoff(question, day, range.dates());
        return new ResolvedTimeIntent(
                range.dates(), range.relative(), range.n(), grain, compare, days, cutoff);
    }

    private static ResolvedTimeIntent inheritPreviousTime(
            @Nullable QuestionFrame prev, boolean followUp, boolean mentionedTime) {
        if (mentionedTime) {
            throw new VerificationException("原问题明确提及了时间范围，必须提供对应的 time 字段");
        }
        if (!followUp || prev == null) {
            return new ResolvedTimeIntent(null, null, null, null, null, null, null);
        }
        return new ResolvedTimeIntent(
                prev.dates(),
                prev.range(),
                prev.n(),
                prev.grain(),
                prev.compare(),
                prev.extra().days(),
                prev.extra().cutoffPeriod());
    }

    private static TimeRangeValues parseTimeRange(
            SemanticIntent.TimeIntent time, Turn turn, boolean followUp, boolean mentionedTime) {
        boolean hasRange = time.range() != null || time.start() != null || time.end() != null;
        if (!hasRange && mentionedTime) {
            throw new VerificationException("原问题明确提及了时间范围，time 中必须提供 range 或 start/end");
        }
        if (hasRange && turn.previous() == null && !mentionedTime) {
            throw new VerificationException("原问题未指定时间范围，不得自行补充 time.range");
        }
        TimeRangeValues resolved =
                time.start() != null || time.end() != null
                        ? parseAbsoluteRange(time.start(), time.end())
                        : parseRelativeRange(time.range(), time.n());
        QuestionFrame prev = turn.previous();
        if (followUp && prev != null && !mentionedTime) {
            if (!Objects.equals(resolved.dates(), prev.dates())
                    || !Objects.equals(resolved.relative(), prev.range())
                    || !Objects.equals(resolved.n(), prev.n())) {
                throw new VerificationException("追问未提及时间变更，必须沿用上一轮的时间范围");
            }
        }
        return resolved;
    }

    private static TimeRangeValues parseAbsoluteRange(
            @Nullable String startText, @Nullable String endText) {
        if (startText == null || endText == null) {
            throw new VerificationException("绝对日期范围必须同时提供 start 和 end");
        }
        try {
            LocalDate start = LocalDate.parse(startText);
            LocalDate end = LocalDate.parse(endText);
            if (start.isAfter(end)) {
                throw new VerificationException("开始日期不能晚于结束日期");
            }
            return new TimeRangeValues(new Dates(start, end), null, null);
        } catch (DateTimeParseException ex) {
            throw new VerificationException("无效的日期格式，应为 YYYY-MM-DD");
        }
    }

    private static TimeRangeValues parseRelativeRange(
            @Nullable String rawRange, @Nullable Integer rawN) {
        if (rawRange == null) {
            return new TimeRangeValues(null, null, null);
        }
        String key = rawRange.strip().toLowerCase(Locale.ROOT);
        if (!RELATIVE_RANGES.contains(key)) {
            throw new VerificationException("不支持的相对时间范围: " + key);
        }
        Integer n = null;
        if (key.startsWith("last_n_")) {
            if (rawN == null || rawN < 1 || rawN > 3660) {
                throw new VerificationException("相对滚动时间 " + key + " 需要有效的正整数 n");
            }
            n = rawN;
        }
        return new TimeRangeValues(null, key, n);
    }

    private static @Nullable String validatedEnum(
            @Nullable String raw, Set<String> allowed, String errorPrefix) {
        if (raw == null) {
            return null;
        }
        String normalized = raw.strip().toLowerCase(Locale.ROOT);
        if (!allowed.contains(normalized)) {
            throw new VerificationException(errorPrefix + normalized);
        }
        return normalized;
    }

    private static @Nullable String resolveCutoff(String question, Day day, @Nullable Dates dates) {
        if (dates == null) {
            return null;
        }
        TimePhrases.Range phraseRange = TimePhrases.range(question, day);
        return phraseRange != null && dates.equals(phraseRange.dates())
                ? phraseRange.cutoffPeriod()
                : null;
    }

    static boolean hasTimeCue(String question, Day day) {
        return TimePhrases.range(question, day) != null
                || ISO_OR_YEAR.matcher(question).find()
                || MONTH_CUE.matcher(question).find()
                || PERIOD_CUE.matcher(question).find();
    }

    static boolean hasGrainCue(String question, Day day) {
        return TimePhrases.grain(question, TimePhrases.range(question, day)) != null
                || GRAIN_CUE.matcher(question).find();
    }

    private record DerivedPlan(@Nullable String calc, Extra.@Nullable Streak streak) {}

    private static DerivedPlan verifyDerived(
            List<SemanticIntent.DerivedIntent> derived,
            List<String> metricKeys,
            List<String> dimKeys,
            ResolvedTimeIntent time,
            List<SemanticIntent.OrderIntent> orderBy,
            @Nullable Integer limit) {
        String calc = null;
        Extra.Streak streak = null;
        for (var d : derived) {
            String expr = d.expr().replaceAll("\\s+", "");
            if (expr.startsWith("ratio(") && expr.endsWith(")")) {
                verifyRatioOperands(expr, metricKeys);
                calc = assignSingleCalc(calc, QuestionFrame.RATIO, expr);
            } else if (expr.startsWith("share(") && expr.endsWith(")")) {
                verifySingleDerivedOperand(
                        "share", expr.substring(6, expr.length() - 1), metricKeys);
                calc = assignSingleCalc(calc, QuestionFrame.SHARE, expr);
            } else if (expr.startsWith("daily(") && expr.endsWith(")")) {
                verifySingleDerivedOperand(
                        "daily", expr.substring(6, expr.length() - 1), metricKeys);
                calc = assignSingleCalc(calc, QuestionFrame.DAILY, expr);
            } else if ((expr.startsWith("falls(") || expr.startsWith("rises("))
                    && expr.endsWith(")")) {
                if (streak != null) {
                    throw new VerificationException("暂不支持同时声明多个连续变化条件: " + expr);
                }
                streak = parseStreak(expr, metricKeys, dimKeys);
            } else if (expr.startsWith("delta(") && expr.endsWith(")")) {
                verifyDeltaDerived(d, expr, metricKeys, time, orderBy, limit);
            } else {
                throw new VerificationException("当前不支持的派生计算表达式: " + d.expr());
            }
        }
        return new DerivedPlan(calc, streak);
    }

    private static String assignSingleCalc(@Nullable String current, String next, String expr) {
        if (current != null) {
            throw new VerificationException("单次查询仅支持一个派生计算方式，不能同时使用: " + expr);
        }
        return next;
    }

    private static Extra.Streak parseStreak(
            String expr, List<String> metricKeys, List<String> dimKeys) {
        boolean falls = expr.startsWith("falls(");
        String body = expr.substring(6, expr.length() - 1);
        String[] parts = body.split(",");
        if (parts.length != 2
                || metricKeys.size() != 1
                || !metricKeys.getFirst().equals(parts[0])
                || dimKeys.isEmpty()) {
            throw new VerificationException("连续变化条件仅支持单指标分组查询且指标须在 metrics 中声明: " + expr);
        }
        try {
            int periods = Integer.parseInt(parts[1]);
            if (periods < 2 || periods > 36) {
                throw new VerificationException("连续变化期数需在 2 到 36 之间: " + expr);
            }
            return new Extra.Streak(periods, falls, "month");
        } catch (NumberFormatException ex) {
            throw new VerificationException("连续变化期数必须是整数: " + expr);
        }
    }

    private static void verifyDeltaDerived(
            SemanticIntent.DerivedIntent d,
            String expr,
            List<String> metricKeys,
            ResolvedTimeIntent time,
            List<SemanticIntent.OrderIntent> orderBy,
            @Nullable Integer limit) {
        String operand = expr.substring(6, expr.length() - 1);
        String first = metricKeys.isEmpty() ? "" : metricKeys.getFirst();
        boolean supported =
                time.compare() != null
                        && limit != null
                        && first.equals(operand)
                        && (first + "_delta").equals(d.name())
                        && orderBy.size() == 1
                        && d.name().equals(orderBy.getFirst().field());
        if (!supported) {
            throw new VerificationException("delta 派生计算仅支持在带 compare 与 limit 排名时按增量列排序: " + expr);
        }
    }

    private static void verifyRatioOperands(String expr, List<String> metricKeys) {
        if (metricKeys.size() != 2) {
            throw new VerificationException("ratio 计算需要两个指标");
        }
        String[] parts = expr.substring(6, expr.length() - 1).split(",");
        if (parts.length != 2 || !metricKeys.contains(parts[0]) || !metricKeys.contains(parts[1])) {
            throw new VerificationException("ratio 计算的两个操作数必须均已在 metrics 中声明: " + expr);
        }
        if (!metricKeys.get(0).equals(parts[0]) || !metricKeys.get(1).equals(parts[1])) {
            throw new VerificationException(
                    "ratio 分子分母顺序必须与 metrics 顺序 ["
                            + metricKeys.get(0)
                            + ", "
                            + metricKeys.get(1)
                            + "] 一致: "
                            + expr);
        }
    }

    private static void verifySingleDerivedOperand(
            String fn, String operand, List<String> metricKeys) {
        if (operand.isEmpty() || !metricKeys.contains(operand)) {
            throw new VerificationException(fn + " 计算操作数未在 metrics 中声明: " + operand);
        }
    }

    private static List<Threshold> verifyHaving(
            List<SemanticIntent.HavingCondition> having,
            List<Metric> metrics,
            List<String> dimKeys,
            ResolvedTimeIntent time,
            @Nullable String calc) {
        if (having.isEmpty()) {
            return List.of();
        }
        if (dimKeys.isEmpty() && time.grain() == null) {
            throw new VerificationException("汇总门槛 having 需要先指定分组维度 dimensions 或时间粒度 grain");
        }
        List<Threshold> out = new ArrayList<>();
        for (var h : having) {
            out.add(bindSingleHaving(h, metrics, time.compare(), calc));
        }
        return List.copyOf(out);
    }

    private static Threshold bindSingleHaving(
            SemanticIntent.HavingCondition h,
            List<Metric> metrics,
            @Nullable String compare,
            @Nullable String calc) {
        if (!HAVING_OPS.contains(h.op())) {
            throw new VerificationException("不支持的 having 操作符: " + h.op());
        }
        if (QuestionFrame.RATIO_COLUMN.equals(h.field()) && QuestionFrame.RATIO.equals(calc)) {
            return new Threshold(h.field(), h.op(), h.value());
        }
        Metric targetMetric = findMetricInList(h.field(), metrics);
        if (targetMetric != null) {
            BigDecimal scaled =
                    IntentFilterBinder.convertUnitIfPresent(
                            h.value(), h.unit(), Objects.toString(targetMetric.unit(), ""));
            return new Threshold(targetMetric.key(), h.op(), scaled);
        }
        if (compare != null) {
            for (Metric m : metrics) {
                if (h.field().equals(m.key() + "_" + compare)) {
                    return new Threshold(m.key(), h.op(), h.value(), Threshold.CHANGE);
                }
                if (h.field().equals(m.key() + "_" + compare + "_diff")) {
                    return new Threshold(m.key(), h.op(), h.value(), Threshold.POINTS);
                }
            }
        }
        throw new VerificationException("having 门槛字段未在 metrics 中声明: " + h.field());
    }

    private static @Nullable Metric findMetricInList(String raw, List<Metric> metrics) {
        for (Metric m : metrics) {
            if (m.key().equals(raw)
                    || m.name().equalsIgnoreCase(raw)
                    || m.synonyms().stream().anyMatch(s -> s.equalsIgnoreCase(raw))) {
                return m;
            }
        }
        return null;
    }

    private static Pattern monthCuePattern() {
        List<String> names = new ArrayList<>();
        for (var month : java.time.Month.values()) {
            String full = month.name().toLowerCase(Locale.ROOT);
            names.add(full);
            if (full.length() > 3) {
                names.add(full.substring(0, 3));
            }
        }
        return Pattern.compile("(?i)\\b(?:" + String.join("|", names) + ")\\b");
    }

    private static boolean leaksSql(String text) {
        String lower = " " + text.toLowerCase(Locale.ROOT) + " ";
        for (String kw : SQL_KEYWORDS) {
            if (lower.contains(kw)) {
                return true;
            }
        }
        return false;
    }
}
