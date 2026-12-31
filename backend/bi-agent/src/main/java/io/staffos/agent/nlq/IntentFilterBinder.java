package io.staffos.agent.nlq;

import io.staffos.agent.nlq.SemanticIntentVerifier.TargetDatasets;
import io.staffos.agent.nlq.SemanticIntentVerifier.VerificationException;
import io.staffos.common.Scope;
import io.staffos.query.QueryService;
import io.staffos.semantic.model.Dataset;
import io.staffos.semantic.model.Dataset.DatasetField;
import io.staffos.semantic.model.Dimension;
import io.staffos.semantic.model.Enums.SemanticType;
import io.staffos.semantic.model.Metric;
import io.staffos.semantic.model.MetricCaliber;
import io.staffos.semantic.model.SemanticModel;
import io.staffos.semantic.service.SemanticSearch;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;

/** 负责结构化语义意图中维度成员与单条记录数值筛选的确定性绑定与授权取值核验。 */
final class IntentFilterBinder {
    private static final int SENSITIVE_LEVEL = 2;
    private static final Set<String> MEMBER_OPS = Set.of("eq", "ne", "in", "not_in");
    private static final Set<String> NUMERIC_OPS = Set.of("gt", "gte", "lt", "lte", "eq", "ne");
    private static final Pattern DROP_FILTER_CUE = Pattern.compile("(?:去掉|取消|移除|不限)");
    private static final Pattern DROP_ALL_FILTERS = Pattern.compile("(?:所有|全部|不限)(?:条件|筛选)");
    private static final Pattern DROP_HAVING_CUE =
            Pattern.compile("(?:去掉|取消|移除|不限)[^，,。；;]{0,12}(?:门槛|限制|阈值|约束)");
    private static final Pattern DROP_ORDER_CUE =
            Pattern.compile("(?:去掉|取消|移除|不限)[^，,。；;]{0,12}(?:排名|前几|限制|约束)|全部");
    private static final Pattern DROP_GROUP_CUE =
            Pattern.compile("(?:去掉|取消|不按|不分)[^，,。；;]{0,8}(?:分组|维度|拆分)");
    private static final Pattern DROP_DERIVED_CUE =
            Pattern.compile("(?:去掉|取消|移除|不看)[^，,。；;]{0,8}(?:占比|比率|日均|连续)");

    private IntentFilterBinder() {}

    record BoundFilters(
            Map<String, List<String>> filters,
            Map<String, List<String>> excluded,
            List<Extra.RowLimit> rowLimits,
            boolean either,
            ParseOutcome.@Nullable Clarify ambiguity) {}

    private record EntityResolution(
            @Nullable String canonical, @Nullable AmbiguousEntity ambiguity) {}

    private record AmbiguousEntity(String raw, String dimName, List<String> candidates) {
        ParseOutcome.Clarify withOriginal(String question) {
            return new ParseOutcome.Clarify(
                    "「"
                            + raw
                            + "」在"
                            + dimName
                            + "中对应多个取值，请明确指定："
                            + String.join("、", candidates)
                            + "。",
                    "revise",
                    question,
                    List.of());
        }
    }

    static BoundFilters bindAll(
            String question,
            SemanticIntent.QuerySpec spec,
            TargetDatasets target,
            List<Metric> metrics,
            SemanticModel model,
            Scope scope,
            QueryService queries) {
        Map<String, List<String>> filters = new LinkedHashMap<>();
        Map<String, List<String>> excluded = new LinkedHashMap<>();
        List<Extra.RowLimit> rowLimits = new ArrayList<>();
        boolean isOr = "OR".equals(spec.filterLogic());
        TargetCtx ctx = new TargetCtx(target, metrics, model, scope, queries, isOr);
        for (SemanticIntent.RowFilter rf : spec.rowFilters()) {
            ParseOutcome.Clarify ambiguity =
                    bindOne(question, rf, ctx, filters, excluded, rowLimits);
            if (ambiguity != null) {
                return new BoundFilters(filters, excluded, rowLimits, false, ambiguity);
            }
        }
        if (isOr && (!excluded.isEmpty() || !rowLimits.isEmpty() || filters.size() != 2)) {
            throw new VerificationException("OR 筛选仅支持连接两个不同维度的正向成员条件，不能混用排除或单行数值条件");
        }
        return new BoundFilters(filters, excluded, rowLimits, isOr, null);
    }

    static boolean hasDropCue(String question) {
        return DROP_FILTER_CUE.matcher(question).find();
    }

    static boolean hasHavingDropCue(String question) {
        return DROP_HAVING_CUE.matcher(question).find();
    }

    static boolean hasOrderDropCue(String question) {
        return DROP_ORDER_CUE.matcher(question).find();
    }

    static boolean hasGroupDropCue(String question) {
        return DROP_GROUP_CUE.matcher(question).find()
                || question.contains("总计")
                || question.contains("汇总")
                || question.contains("合计")
                || question.contains("整体");
    }

    static boolean hasDerivedDropCue(String question) {
        return DROP_DERIVED_CUE.matcher(question).find();
    }

    static BoundFilters inheritFollowUp(
            String question,
            BoundFilters bound,
            Turn turn,
            boolean followUp,
            TargetDatasets target,
            SemanticModel model,
            Scope scope) {
        QuestionFrame prev = turn.previous();
        if (!followUp || prev == null) {
            return bound;
        }
        boolean hasPrev =
                !prev.filters().isEmpty()
                        || !prev.excluded().isEmpty()
                        || !prev.extra().rows().isEmpty();
        if (!hasPrev) {
            return bound;
        }
        validateOrFollowUp(question, bound, prev, model);
        Map<String, List<String>> filters = new LinkedHashMap<>(bound.filters());
        Map<String, List<String>> excluded = new LinkedHashMap<>(bound.excluded());
        List<Extra.RowLimit> rowLimits = new ArrayList<>(bound.rowLimits());
        if (!bound.either()) {
            inheritMemberMap(question, prev.filters(), filters, target, model, scope);
        }
        inheritMemberMap(question, prev.excluded(), excluded, target, model, scope);
        inheritRowLimits(question, prev, target, rowLimits);
        boolean either =
                bound.either()
                        || (prev.extra().either()
                                && bound.filters().isEmpty()
                                && filters.size() == 2
                                && filters.keySet().equals(prev.filters().keySet()));
        return new BoundFilters(filters, excluded, rowLimits, either, null);
    }

    private static void validateOrFollowUp(
            String question, BoundFilters bound, QuestionFrame prev, SemanticModel model) {
        if (bound.either() && !prev.extra().either()) {
            boolean keepsAll =
                    prev.filters().entrySet().stream()
                            .filter(e ->
                                    !isDimensionDropped(question, e.getKey(), e.getValue(), model))
                            .allMatch(e -> bound.filters().containsKey(e.getKey()));
            if (!keepsAll) {
                throw new VerificationException("上一轮包含其他维度筛选，无法与新增 OR 条件同时保留");
            }
        }
        if (!bound.either() && prev.extra().either() && !bound.filters().isEmpty()) {
            throw new VerificationException("上一轮包含 OR 组合条件，请显式提供完整筛选逻辑与全部成员条件");
        }
    }

    private static void inheritRowLimits(
            String question,
            QuestionFrame prev,
            TargetDatasets target,
            List<Extra.RowLimit> rowLimits) {
        if (target.crossFact() || prev.extra().rows().isEmpty()) {
            return;
        }
        Dataset primary = target.datasets().getFirst();
        List<Extra.RowLimit> incoming = List.copyOf(rowLimits);
        for (Extra.RowLimit r : prev.extra().rows()) {
            boolean overridden =
                    incoming.stream()
                            .anyMatch(n ->
                                    n.field().equals(r.field()) && overridesBound(r.op(), n.op()));
            if (!overridden
                    && !isRowLimitDropped(question, r)
                    && primary.field(r.field()).isPresent()
                    && !rowLimits.contains(r)) {
                rowLimits.add(r);
            }
        }
    }

    static boolean overridesBound(String priorOp, String nextOp) {
        if (priorOp.equals(nextOp)) {
            return true;
        }
        boolean priorLower = "gt".equals(priorOp) || "gte".equals(priorOp);
        boolean nextLower = "gt".equals(nextOp) || "gte".equals(nextOp);
        if (priorLower && nextLower) {
            return true;
        }
        boolean priorUpper = "lt".equals(priorOp) || "lte".equals(priorOp);
        boolean nextUpper = "lt".equals(nextOp) || "lte".equals(nextOp);
        if (priorUpper && nextUpper) {
            return true;
        }
        return "eq".equals(nextOp) || "is_null".equals(nextOp);
    }

    private static void inheritMemberMap(
            String question,
            Map<String, List<String>> source,
            Map<String, List<String>> dest,
            TargetDatasets target,
            SemanticModel model,
            Scope scope) {
        for (var entry : source.entrySet()) {
            String dimKey = entry.getKey();
            if (dest.containsKey(dimKey)
                    || isDimensionDropped(question, dimKey, entry.getValue(), model)) {
                continue;
            }
            if (tryResolveDimension(dimKey, target.datasets(), model, scope) != null) {
                dest.put(dimKey, new ArrayList<>(entry.getValue()));
            }
        }
    }

    private static boolean isDimensionDropped(
            String question, String dimKey, List<String> values, SemanticModel model) {
        if (!hasDropCue(question)) {
            return false;
        }
        if (DROP_ALL_FILTERS.matcher(question).find()) {
            return true;
        }
        for (String val : values) {
            if (val != null && !val.isBlank() && question.contains(val)) {
                return true;
            }
        }
        Dimension dim = model.dimension(dimKey).orElse(null);
        if (dim == null) {
            return false;
        }
        if (question.contains(dim.name())) {
            return true;
        }
        return dim.synonyms().stream().anyMatch(s -> !s.isBlank() && question.contains(s));
    }

    private static boolean isRowLimitDropped(String question, Extra.RowLimit limit) {
        if (!hasDropCue(question)) {
            return false;
        }
        if (DROP_ALL_FILTERS.matcher(question).find()
                || question.contains("单笔")
                || question.contains("单条")) {
            return true;
        }
        if (!limit.name().isBlank() && question.contains(limit.name())) {
            return true;
        }
        String num = limit.value().stripTrailingZeros().toPlainString();
        return !num.isEmpty() && question.contains(num);
    }

    private record TargetCtx(
            TargetDatasets target,
            List<Metric> metrics,
            SemanticModel model,
            Scope scope,
            QueryService queries,
            boolean isOr) {}

    private static ParseOutcome.@Nullable Clarify bindOne(
            String question,
            SemanticIntent.RowFilter rf,
            TargetCtx ctx,
            Map<String, List<String>> filters,
            Map<String, List<String>> excluded,
            List<Extra.RowLimit> rowLimits) {
        String op = rf.op();
        if ("is_null".equals(op) || "is_not_null".equals(op)) {
            bindNullFilter(rf, ctx, rowLimits);
            return null;
        }
        Dimension dim =
                tryResolveDimension(rf.field(), ctx.target().datasets(), ctx.model(), ctx.scope());
        if (dim != null && MEMBER_OPS.contains(op)) {
            return bindMemberFilter(question, rf, dim, ctx, filters, excluded);
        }
        bindNumericRowFilter(rf, ctx, rowLimits);
        return null;
    }

    private static void bindNullFilter(
            SemanticIntent.RowFilter rf, TargetCtx ctx, List<Extra.RowLimit> rowLimits) {
        if (ctx.target().crossFact()) {
            throw new VerificationException("跨事实查询暂不支持单行判空筛选");
        }
        if (!"is_null".equals(rf.op())) {
            throw new VerificationException("暂不支持 is_not_null 筛选操作符");
        }
        Dataset ds = ctx.target().datasets().getFirst();
        DatasetField field =
                resolveDatasetField(rf.field(), ds, ctx.metrics(), ctx.model(), ctx.scope());
        rowLimits.add(
                new Extra.RowLimit(
                        field.key(),
                        fieldDisplayName(field, ctx.model()),
                        "",
                        "is_null",
                        BigDecimal.ZERO,
                        ""));
    }

    private static ParseOutcome.@Nullable Clarify bindMemberFilter(
            String question,
            SemanticIntent.RowFilter rf,
            Dimension dim,
            TargetCtx ctx,
            Map<String, List<String>> filters,
            Map<String, List<String>> excluded) {
        List<String> rawValues = extractStringValues(rf.value());
        if (rawValues.isEmpty()) {
            throw new VerificationException("维度筛选缺少取值: " + dim.key());
        }
        List<String> canonical = new ArrayList<>();
        Dataset primaryDs = ctx.target().datasets().getFirst();
        for (String rawVal : rawValues) {
            EntityResolution resolved =
                    resolveEntityValue(
                            dim, primaryDs, rawVal, ctx.model(), ctx.scope(), ctx.queries());
            AmbiguousEntity ambiguity = resolved.ambiguity();
            if (ambiguity != null) {
                return ambiguity.withOriginal(question);
            }
            addUnique(canonical, resolved.canonical());
        }
        boolean negative = "ne".equals(rf.op()) || "not_in".equals(rf.op());
        if (!negative && !ctx.isOr() && filters.containsKey(dim.key())) {
            List<String> existing = filters.get(dim.key());
            existing.retainAll(canonical);
            if (existing.isEmpty()) {
                throw new VerificationException("维度 " + dim.name() + " 的多个 AND 条件没有交集，存在冲突");
            }
            return null;
        }
        Map<String, List<String>> dest = negative ? excluded : filters;
        List<String> existing = dest.computeIfAbsent(dim.key(), k -> new ArrayList<>());
        canonical.forEach(v -> addUnique(existing, v));
        return null;
    }

    private static void bindNumericRowFilter(
            SemanticIntent.RowFilter rf, TargetCtx ctx, List<Extra.RowLimit> rowLimits) {
        if (!NUMERIC_OPS.contains(rf.op())) {
            throw new VerificationException("不支持的筛选操作符: " + rf.op());
        }
        if (ctx.target().crossFact()) {
            throw new VerificationException("跨数据集查询暂不支持单条记录数值筛选");
        }
        Dataset ds = ctx.target().datasets().getFirst();
        DatasetField field =
                resolveDatasetField(rf.field(), ds, ctx.metrics(), ctx.model(), ctx.scope());
        if (field.semanticType() != SemanticType.MEASURE || field.calculated()) {
            throw new VerificationException("字段 " + field.key() + " 不能作为单条记录数值筛选条件");
        }
        BigDecimal value = parseFilterNumber(rf.value());
        String targetUnit =
                metricUnitForField(ctx.metrics(), ds, ctx.model(), ctx.scope(), field.key());
        BigDecimal scaled = convertUnitIfPresent(value, rf.unit(), targetUnit);
        rowLimits.add(
                new Extra.RowLimit(
                        field.key(),
                        fieldDisplayName(field, ctx.model()),
                        "",
                        rf.op(),
                        scaled,
                        targetUnit));
    }

    private static EntityResolution resolveEntityValue(
            Dimension dim,
            Dataset ds,
            String rawVal,
            SemanticModel model,
            Scope scope,
            QueryService queries) {
        var matched = dim.findValue(rawVal);
        if (matched.isPresent()) {
            return new EntityResolution(matched.get().value(), null);
        }
        if (!dim.values().isEmpty()) {
            List<String> allVals =
                    dim.values().stream().map(Dimension.DimensionValue::value).toList();
            return matchAgainstCatalogValues(dim, rawVal, allVals, true);
        }
        var field = ds.fieldForDimension(dim.key()).orElse(null);
        if (field != null && field.sensitivity() >= SENSITIVE_LEVEL) {
            return new EntityResolution(rawVal, null);
        }
        var fetched = queries.values(dim.key(), ds, model, scope, List.of()).orElse(null);
        if (fetched == null) {
            return new EntityResolution(rawVal, null);
        }
        if (fetched.complete()) {
            return matchAgainstCatalogValues(dim, rawVal, fetched.values(), true);
        }
        var exactProbe = queries.values(dim.key(), ds, model, scope, List.of(rawVal)).orElse(null);
        if (exactProbe != null && !exactProbe.values().isEmpty()) {
            return new EntityResolution(exactProbe.values().getFirst(), null);
        }
        throw new VerificationException(
                "维度 " + dim.name() + "(" + dim.key() + ") 中未找到取值「" + rawVal + "」");
    }

    private static EntityResolution matchAgainstCatalogValues(
            Dimension dim, String rawVal, List<String> allVals, boolean complete) {
        for (String v : allVals) {
            if (v.equalsIgnoreCase(rawVal)) {
                return new EntityResolution(v, null);
            }
        }
        if (!IntentCatalogContext.isFreeTextNote(dim.key(), dim.name())) {
            EntityNames names = new EntityNames(dim.name(), allVals);
            List<String> shortened = List.copyOf(names.shortened(rawVal));
            if (shortened.size() == 1) {
                return new EntityResolution(shortened.getFirst(), null);
            }
            if (shortened.size() > 1) {
                return new EntityResolution(
                        null,
                        new AmbiguousEntity(
                                rawVal, dim.name(), shortened.stream().limit(6).toList()));
            }
            List<String> partial = names.partial(rawVal);
            if (partial.size() == 1) {
                return new EntityResolution(partial.getFirst(), null);
            }
            if (partial.size() > 1) {
                return new EntityResolution(
                        null,
                        new AmbiguousEntity(
                                rawVal, dim.name(), partial.stream().limit(6).toList()));
            }
        }
        if (complete) {
            String sample = allVals.stream().limit(10).collect(Collectors.joining("、"));
            throw new VerificationException(
                    "维度 "
                            + dim.name()
                            + "("
                            + dim.key()
                            + ") 中不存在取值「"
                            + rawVal
                            + "」；可用取值示例："
                            + sample);
        }
        return new EntityResolution(rawVal, null);
    }

    private static @Nullable Dimension tryResolveDimension(
            String raw, List<Dataset> datasets, SemanticModel model, Scope scope) {
        try {
            return SemanticIntentVerifier.resolveDimension(raw, datasets, model, scope);
        } catch (VerificationException ignored) {
            return null;
        }
    }

    private static DatasetField resolveDatasetField(
            String raw, Dataset ds, List<Metric> metrics, SemanticModel model, Scope scope) {
        var direct = ds.field(raw).filter(f -> f.sensitivity() <= scope.clearance());
        if (direct.isPresent()) {
            return direct.get();
        }
        var byMetricKey = fieldFromMetricKey(raw, ds, model, scope);
        if (byMetricKey != null) {
            return byMetricKey;
        }
        List<DatasetField> byDesc =
                ds.fields().stream()
                        .filter(f -> f.sensitivity() <= scope.clearance())
                        .filter(f ->
                                f.description() != null && f.description().equalsIgnoreCase(raw))
                        .toList();
        if (byDesc.size() == 1) {
            return byDesc.getFirst();
        }
        var byMetricName = fieldFromMetricName(raw, ds, metrics, model, scope);
        if (byMetricName != null) {
            return byMetricName;
        }
        throw new VerificationException("数据集 " + ds.key() + " 中未找到授权字段: " + raw);
    }

    private static @Nullable DatasetField fieldFromMetricKey(
            String raw, Dataset ds, SemanticModel model, Scope scope) {
        var metric =
                model.metric(raw)
                        .filter(m -> SemanticSearch.queryable(model, m, scope))
                        .orElse(null);
        if (metric == null) {
            return null;
        }
        return aggregationField(metric, ds, model, scope);
    }

    private static @Nullable DatasetField fieldFromMetricName(
            String raw, Dataset ds, List<Metric> metrics, SemanticModel model, Scope scope) {
        for (Metric m : metrics) {
            if (m.name().equalsIgnoreCase(raw)
                    || m.synonyms().stream().anyMatch(s -> s.equalsIgnoreCase(raw))) {
                DatasetField found = aggregationField(m, ds, model, scope);
                if (found != null) {
                    return found;
                }
            }
        }
        return null;
    }

    private static @Nullable DatasetField aggregationField(
            Metric metric, Dataset ds, SemanticModel model, Scope scope) {
        MetricCaliber c = IntentCatalogContext.defaultCaliber(model, metric);
        var agg = c == null ? null : c.aggregation();
        String aggField = agg == null ? null : agg.field();
        if (aggField == null || !ds.key().equals(c.dataset())) {
            return null;
        }
        return ds.field(aggField).filter(f -> f.sensitivity() <= scope.clearance()).orElse(null);
    }

    private static String metricUnitForField(
            List<Metric> metrics, Dataset ds, SemanticModel model, Scope scope, String fieldKey) {
        for (Metric m : metrics) {
            String unit = unitOnDatasetField(m, ds.key(), fieldKey, model);
            if (!unit.isBlank()) {
                return unit;
            }
        }
        String resolved = "";
        for (Metric m : model.metrics()) {
            if (!SemanticSearch.queryable(model, m, scope)) {
                continue;
            }
            String unit = unitOnDatasetField(m, ds.key(), fieldKey, model);
            if (unit.isBlank()) {
                continue;
            }
            if (resolved.isBlank()) {
                resolved = unit;
            } else if (!resolved.equals(unit)) {
                return "";
            }
        }
        return resolved;
    }

    private static String unitOnDatasetField(
            Metric m, String dsKey, String fieldKey, SemanticModel model) {
        MetricCaliber c = IntentCatalogContext.defaultCaliber(model, m);
        var agg = c == null ? null : c.aggregation();
        if (agg == null || !dsKey.equals(c.dataset()) || !fieldKey.equals(agg.field())) {
            return "";
        }
        return m.unit() == null ? "" : m.unit().strip();
    }

    private static String fieldDisplayName(DatasetField field, SemanticModel model) {
        if (field.description() != null && !field.description().isBlank()) {
            return field.description();
        }
        if (field.dimension() != null) {
            return model.dimension(field.dimension()).map(Dimension::name).orElse(field.key());
        }
        return field.key();
    }

    private static List<String> extractStringValues(@Nullable Object value) {
        if (value == null) {
            return List.of();
        }
        List<String> out = new ArrayList<>();
        if (value instanceof List<?> list) {
            for (Object item : list) {
                String s = Objects.toString(item, "").strip();
                if (!s.isEmpty()) {
                    out.add(s);
                }
            }
        } else {
            String s = Objects.toString(value, "").strip();
            if (!s.isEmpty()) {
                out.add(s);
            }
        }
        return List.copyOf(out);
    }

    private static BigDecimal parseFilterNumber(@Nullable Object value) {
        if (value instanceof BigDecimal bd) {
            return bd;
        }
        if (value instanceof Number num) {
            return new BigDecimal(num.toString());
        }
        String text = Objects.toString(value, "").strip();
        try {
            return new BigDecimal(text);
        } catch (NumberFormatException ex) {
            throw new VerificationException("数值筛选条件的值不是有效数字: " + text);
        }
    }

    static BigDecimal convertUnitIfPresent(
            BigDecimal value, @Nullable String fromUnit, String toUnit) {
        if (fromUnit == null || fromUnit.isBlank()) {
            return value;
        }
        if (toUnit.isBlank()) {
            throw new VerificationException("字段未声明计量单位，不能直接按「" + fromUnit + "」换算");
        }
        BigDecimal converted = MetricQuantity.convert(value, fromUnit, toUnit);
        if (converted == null) {
            throw new VerificationException(
                    "单位不兼容：条件单位「" + fromUnit + "」与字段单位「" + toUnit + "」无法换算");
        }
        return new BigDecimal(converted.stripTrailingZeros().toPlainString());
    }

    static void addUnique(List<String> list, @Nullable String value) {
        if (value != null && !value.isBlank() && !list.contains(value)) {
            list.add(value);
        }
    }

    record OrderPlan(
            @Nullable Integer top,
            boolean ascending,
            @Nullable String by,
            @Nullable String sorted) {}

    record OrderContext(
            List<String> metricKeys,
            List<String> dimKeys,
            @Nullable String grain,
            @Nullable String compare,
            @Nullable String calc,
            List<Threshold> thresholds) {}

    static OrderPlan inheritOrder(
            String question,
            OrderPlan order,
            SemanticIntent.QuerySpec spec,
            Turn turn,
            boolean followUp,
            OrderContext ctx) {
        QuestionFrame prev = turn.previous();
        if (!followUp
                || prev == null
                || !spec.orderBy().isEmpty()
                || spec.limit() != null
                || hasOrderDropCue(question)) {
            return order;
        }
        if (ctx.dimKeys().isEmpty() && ctx.grain() == null) {
            return order;
        }
        if (prev.top() != null && canInheritTop(prev, ctx)) {
            return new OrderPlan(prev.top(), prev.ascending(), prev.by(), null);
        }
        String prevSorted = prev.extra().sorted();
        if (prevSorted != null && canInheritUnlimitedSort(ctx)) {
            return new OrderPlan(null, false, null, prevSorted);
        }
        return order;
    }

    private static boolean canInheritTop(QuestionFrame prev, OrderContext ctx) {
        boolean metricFits =
                QuestionFrame.RATIO.equals(ctx.calc())
                        ? QuestionFrame.RATIO.equals(prev.calc())
                        : !ctx.metricKeys().isEmpty()
                                && (prev.metrics().isEmpty()
                                        || prev.metrics()
                                                .getFirst()
                                                .equals(ctx.metricKeys().getFirst())
                                        || ctx.metricKeys().size() == 1);
        boolean byFits =
                prev.by() == null
                        || (ctx.compare() != null
                                && (!QuestionFrame.AMOUNT.equals(prev.by())
                                        || !QuestionFrame.RATIO.equals(ctx.calc())));
        return metricFits && byFits;
    }

    private static boolean canInheritUnlimitedSort(OrderContext ctx) {
        return ctx.metricKeys().size() == 1
                && ctx.calc() == null
                && ctx.thresholds().stream().noneMatch(t -> t.derived() != null)
                && (ctx.grain() != null ? ctx.dimKeys().isEmpty() : !ctx.dimKeys().isEmpty());
    }

    static OrderPlan verifyOrder(
            List<SemanticIntent.OrderIntent> orderBy,
            @Nullable Integer limit,
            List<SemanticIntent.DerivedIntent> derived,
            List<String> metricKeys,
            List<String> dimKeys,
            @Nullable String grain,
            @Nullable String compare,
            @Nullable String calc,
            List<Threshold> thresholds) {
        if (limit != null && (limit < 1 || limit > 500)) {
            throw new VerificationException("limit 必须在 1 到 500 之间");
        }
        if (orderBy.isEmpty()) {
            if (limit != null) {
                throw new VerificationException("指定 limit 排名条数时必须同时提供 order_by 排序字段");
            }
            return new OrderPlan(null, false, null, null);
        }
        if (orderBy.size() > 1) {
            throw new VerificationException("当前仅支持单个排序字段 order_by，不支持多字段复合排序");
        }
        SemanticIntent.OrderIntent primary = orderBy.getFirst();
        if (limit == null && grain != null && "period".equals(primary.field()) && !primary.desc()) {
            return new OrderPlan(null, false, null, null);
        }
        String by = resolveOrderByChange(primary.field(), compare, metricKeys, derived, calc);
        boolean metricOrder =
                by != null
                        || metricKeys.contains(primary.field())
                        || QuestionFrame.RATIO.equals(calc)
                                && QuestionFrame.RATIO_COLUMN.equals(primary.field());
        if (!metricOrder && !dimKeys.contains(primary.field())) {
            throw new VerificationException("排序字段 " + primary.field() + " 必须是已选指标或分组维度");
        }
        if (limit != null) {
            if (!metricOrder) {
                throw new VerificationException("带 limit 的排名排序字段必须是指标或计算列");
            }
            verifyRankingTarget(primary.field(), by, metricKeys, calc);
            return new OrderPlan(limit, !primary.desc(), by, null);
        }
        return verifyUnlimitedSort(primary, by, metricKeys, dimKeys, grain, calc, thresholds);
    }

    private static OrderPlan verifyUnlimitedSort(
            SemanticIntent.OrderIntent primary,
            @Nullable String by,
            List<String> metricKeys,
            List<String> dimKeys,
            @Nullable String grain,
            @Nullable String calc,
            List<Threshold> thresholds) {
        if (by != null) {
            throw new VerificationException("按对比变化列 " + primary.field() + " 排序必须同时指定 limit");
        }
        boolean canKeep =
                metricKeys.size() == 1
                        && metricKeys.getFirst().equals(primary.field())
                        && calc == null
                        && thresholds.stream().noneMatch(t -> t.derived() != null)
                        && (grain != null ? dimKeys.isEmpty() : !dimKeys.isEmpty());
        if (!canKeep) {
            throw new VerificationException(
                    "无 limit 排序当前仅支持单指标分组或纯时序按该指标排序，无法保留按 " + primary.field() + " 的无上限排序");
        }
        return new OrderPlan(null, false, null, primary.desc() ? Extra.HIGHEST : Extra.LOWEST);
    }

    private static void verifyRankingTarget(
            String field, @Nullable String by, List<String> metricKeys, @Nullable String calc) {
        if (by != null) {
            return;
        }
        if (QuestionFrame.RATIO.equals(calc)) {
            if (!QuestionFrame.RATIO_COLUMN.equals(field)) {
                throw new VerificationException("比率排名只能按 " + QuestionFrame.RATIO_COLUMN + " 排序");
            }
            return;
        }
        if (!metricKeys.isEmpty() && !metricKeys.getFirst().equals(field)) {
            throw new VerificationException(
                    "按指标 "
                            + field
                            + " 排名时必须将其放在 metrics 首位，不能静默改按 "
                            + metricKeys.getFirst()
                            + " 排名");
        }
    }

    private static @Nullable String resolveOrderByChange(
            String field,
            @Nullable String compare,
            List<String> metricKeys,
            List<SemanticIntent.DerivedIntent> derived,
            @Nullable String calc) {
        if (compare == null) {
            return null;
        }
        String first = metricKeys.getFirst();
        boolean ratio = QuestionFrame.RATIO.equals(calc);
        String base = ratio ? QuestionFrame.RATIO_COLUMN : first;
        if (!ratio
                && field.equals(first + "_delta")
                && derived.stream().anyMatch(d -> d.name().equals(first + "_delta"))) {
            return QuestionFrame.AMOUNT;
        }
        if (field.equals(base + "_" + compare)) {
            return Threshold.CHANGE;
        }
        if (field.equals(base + "_" + compare + "_diff")) {
            return Threshold.POINTS;
        }
        return null;
    }
}
