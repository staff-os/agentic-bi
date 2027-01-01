package io.staffos.agent.nlq;

import io.staffos.agent.nlq.IntentBindings.TargetDatasets;
import io.staffos.agent.nlq.IntentBindings.VerificationException;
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
import io.staffos.semantic.service.SemanticSearch.Hit;
import io.staffos.semantic.service.SemanticSearch.Kind;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/** 负责结构化语义意图中维度成员与单条记录数值筛选的确定性绑定与授权取值核验。 */
final class IntentFilterBinder {
    private static final int SENSITIVE_LEVEL = 2;
    private static final Set<String> MEMBER_OPS = Set.of("eq", "ne", "in", "not_in");
    private static final Set<String> NUMERIC_OPS = Set.of("gt", "gte", "lt", "lte", "eq", "ne");
    private static final Pattern COMPARISON = NumericComparison.expression(true);
    private static final Pattern DROP_FILTER_CUE = Pattern.compile("(?:去掉|取消|移除|不限)");
    private static final Pattern DROP_ALL_FILTERS =
            Pattern.compile("(?:(?:去掉|取消|移除)(?:所有|全部)的?|不限)(?:条件|筛选)");
    private static final Pattern DROP_TARGET =
            Pattern.compile("(?:去掉|取消|移除|不限)(?:之前|刚才|原来)?的?(?:那个|这个)?");
    private static final Pattern DROP_END =
            Pattern.compile("(?:的?(?:筛选|条件|限制|过滤|门槛)|[，,。；;？?\\s]|$)");
    private static final Pattern DROP_HAVING_CUE =
            Pattern.compile("(?:去掉|取消|移除|不限)[^，,。；;]{0,12}(?:门槛|限制|阈值|约束)");
    private static final Pattern DROP_ORDER_CUE =
            Pattern.compile("(?:去掉|取消|移除|不限)[^，,。；;]{0,12}(?:排名|前几|限制|约束)|全部显示|显示全部");
    private static final Pattern DROP_GROUP_CUE =
            Pattern.compile("(?:去掉|取消|不按|不分)[^，,。；;]{0,8}(?:分组|维度|拆分)");
    private static final Pattern DROP_DERIVED_CUE =
            Pattern.compile("(?:去掉|取消|移除|不看)[^，,。；;]{0,8}(?:占比|比率|日均|连续)");

    private IntentFilterBinder() {}

    /** 取值证据缺失时禁止再走同一条未核验成员的规则查询。 */
    static final class NoMemberEvidence extends RuntimeException {}

    record BoundFilters(
            Map<String, List<String>> filters,
            Map<String, List<String>> excluded,
            List<Extra.RowLimit> rowLimits,
            boolean either,
            ParseOutcome.@Nullable Clarify ambiguity) {}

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
        Map<String, List<String>> submitted = new LinkedHashMap<>();
        for (SemanticIntent.RowFilter rf : spec.rowFilters()) {
            bindOne(rf, ctx, filters, excluded, rowLimits, submitted);
        }
        if (isOr && (!excluded.isEmpty() || !rowLimits.isEmpty() || filters.size() != 2)) {
            throw new VerificationException("OR 筛选仅支持连接两个不同维度的正向成员条件，不能混用排除或单行数值条件");
        }
        verifyMentions(question, ctx, submitted, excluded);
        verifyRowBounds(question, rowLimits);
        return new BoundFilters(filters, excluded, rowLimits, isOr, null);
    }

    /** 比较符、数字和单位必须同时来自原文的同一段条件。 */
    private static void verifyRowBounds(String question, List<Extra.RowLimit> limits) {
        for (var limit : limits) {
            if ("is_null".equals(limit.op())) {
                var test = SpokenObservation.condition(question);
                if (test == null || test.kind() != SpokenObservation.Kind.EMPTY) {
                    throw new VerificationException("原问题未要求筛选空值");
                }
                continue;
            }
            var expression = COMPARISON.matcher(question);
            boolean supported = false;
            while (expression.find()) {
                String op = NumericComparison.resolve(expression.group(1), expression.group(5));
                if (!limit.op().equals(op)) {
                    continue;
                }
                var value = new BigDecimal(expression.group(2));
                String unit =
                        Objects.toString(expression.group(3), "")
                                + Objects.toString(expression.group(4), "");
                BigDecimal scaled =
                        unit.isBlank() ? value : MetricQuantity.convert(value, unit, limit.unit());
                if (scaled != null && scaled.compareTo(limit.value()) == 0) {
                    supported = true;
                    break;
                }
            }
            if (!supported) {
                throw new VerificationException("单条记录的数值或比较方向与原文不一致");
            }
        }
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
        if (!prev.extra().rows().isEmpty()
                && prev.metrics().stream()
                        .anyMatch(metric ->
                                !model.datasetsOf(metric)
                                        .equals(List.of(target.datasets().getFirst().key())))) {
            throw new VerificationException("不能把上一轮的单条记录条件直接移到另一张事实表");
        }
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
        if (bound.either()) {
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
        if (prev.extra().rows().isEmpty()) {
            return;
        }
        if (target.crossFact()) {
            throw new VerificationException("上一轮单条记录条件不能跨事实表继承");
        }
        Dataset primary = target.datasets().getFirst();
        List<Extra.RowLimit> incoming = List.copyOf(rowLimits);
        for (Extra.RowLimit r : prev.extra().rows()) {
            boolean overridden =
                    incoming.stream()
                            .anyMatch(n ->
                                    n.field().equals(r.field()) && overridesBound(r.op(), n.op()));
            if (!overridden && !isRowLimitDropped(question, r) && !rowLimits.contains(r)) {
                if (primary.field(r.field()).isEmpty()) {
                    throw new VerificationException("新数据集不支持上一轮单条记录条件");
                }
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
            if (tryResolveDimension(dimKey, target.datasets(), model, scope) == null) {
                throw new VerificationException("上一轮筛选无法在全部目标数据集上继续使用");
            }
            dest.put(dimKey, new ArrayList<>(entry.getValue()));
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
        Dimension dim = model.dimension(dimKey).orElse(null);
        if (dim == null) {
            return false;
        }
        if (drops(question, dim.name())
                || dim.synonyms().stream().anyMatch(s -> drops(question, s))) {
            return true;
        }
        long removed = values.stream().filter(v -> drops(question, v)).count();
        if (removed > 0 && removed != values.size()) {
            throw new VerificationException("请明确移除单个成员后要保留的筛选范围");
        }
        return removed > 0;
    }

    /** 删除动作必须紧邻目标，不能跨到同句的其他保留条件。 */
    private static boolean drops(String question, String target) {
        if (target.isBlank()) {
            return false;
        }
        var cue = DROP_TARGET.matcher(question);
        while (cue.find()) {
            if (question.startsWith(target, cue.end())
                    && DROP_END.matcher(question)
                            .region(cue.end() + target.length(), question.length())
                            .lookingAt()) {
                return true;
            }
        }
        return question.contains(target + "不限");
    }

    private static boolean isRowLimitDropped(String question, Extra.RowLimit limit) {
        return DROP_ALL_FILTERS.matcher(question).find()
                || drops(question, limit.name())
                || drops(question, limit.value().stripTrailingZeros().toPlainString());
    }

    private record TargetCtx(
            TargetDatasets target,
            List<Metric> metrics,
            SemanticModel model,
            Scope scope,
            QueryService queries,
            boolean isOr) {}

    private static void bindOne(
            SemanticIntent.RowFilter rf,
            TargetCtx ctx,
            Map<String, List<String>> filters,
            Map<String, List<String>> excluded,
            List<Extra.RowLimit> rowLimits,
            Map<String, List<String>> submitted) {
        String op = rf.op();
        if ("is_null".equals(op) || "is_not_null".equals(op)) {
            if (rf.value() != null || rf.unit() != null) {
                throw new VerificationException("判空筛选不能附加取值或单位");
            }
            bindNullFilter(rf, ctx, rowLimits);
            return;
        }
        Dimension dim =
                tryResolveDimension(rf.field(), ctx.target().datasets(), ctx.model(), ctx.scope());
        if (dim != null && MEMBER_OPS.contains(op)) {
            bindMemberFilter(rf, dim, ctx, filters, excluded, submitted);
            return;
        }
        bindNumericRowFilter(rf, ctx, rowLimits);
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

    private static void bindMemberFilter(
            SemanticIntent.RowFilter rf,
            Dimension dim,
            TargetCtx ctx,
            Map<String, List<String>> filters,
            Map<String, List<String>> excluded,
            Map<String, List<String>> submitted) {
        List<String> rawValues = extractStringValues(rf.value());
        if (rawValues.isEmpty()
                || rf.unit() != null
                || (("eq".equals(rf.op()) || "ne".equals(rf.op())) && rawValues.size() != 1)) {
            throw new VerificationException("维度成员筛选取值或单位不合法");
        }
        var canonical = rawValues.stream().map(v -> canonical(dim, v)).distinct().toList();
        verifyVisible(dim, canonical, ctx.target(), ctx.model(), ctx.scope(), ctx.queries());
        boolean negative = "ne".equals(rf.op()) || "not_in".equals(rf.op());
        if (!negative) {
            var requested = submitted.computeIfAbsent(dim.key(), ignored -> new ArrayList<>());
            canonical.forEach(v -> addUnique(requested, v));
        }
        if (!negative && !ctx.isOr() && filters.containsKey(dim.key())) {
            List<String> existing = filters.get(dim.key());
            existing.retainAll(canonical);
            if (existing.isEmpty()) {
                throw new VerificationException("维度 " + dim.name() + " 的多个 AND 条件没有交集，存在冲突");
            }
            return;
        }
        Map<String, List<String>> dest = negative ? excluded : filters;
        List<String> existing = dest.computeIfAbsent(dim.key(), k -> new ArrayList<>());
        canonical.forEach(v -> addUnique(existing, v));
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

    /** 只承认明确登记的别名；同名或前缀不能替用户选择。 */
    private static String canonical(Dimension dim, String raw) {
        if (dim.values().isEmpty()) {
            return raw;
        }
        var matches =
                dim.values().stream()
                        .filter(v ->
                                v.value().equalsIgnoreCase(raw)
                                        || v.text().equalsIgnoreCase(raw)
                                        || v.aliases().stream()
                                                .anyMatch(a -> a.equalsIgnoreCase(raw)))
                        .map(Dimension.DimensionValue::value)
                        .distinct()
                        .toList();
        if (matches.size() != 1) {
            throw new VerificationException("维度取值缺失或不唯一，请核对「" + raw + "」");
        }
        return matches.getFirst();
    }

    /** 字典只能做名称规范化。每张事实表都必须在当前行列权限下证明整组值存在。 */
    private static void verifyVisible(
            Dimension dim,
            List<String> values,
            TargetDatasets target,
            SemanticModel model,
            Scope scope,
            QueryService queries) {
        for (Dataset ds : target.datasets()) {
            var field = ds.fieldForDimension(dim.key()).orElse(null);
            if (field == null
                    || field.sensitivity() >= SENSITIVE_LEVEL
                    || field.sensitivity() > scope.clearance()) {
                throw new NoMemberEvidence();
            }
            var probe = queries.values(dim.key(), ds, model, scope, values).orElse(null);
            if (probe == null
                    || !probe.complete()
                    || !Set.copyOf(probe.values()).equals(Set.copyOf(values))) {
                throw new NoMemberEvidence();
            }
        }
    }

    static void verifyInherited(
            BoundFilters filters,
            TargetDatasets target,
            SemanticModel model,
            Scope scope,
            QueryService queries) {
        for (var map : List.of(filters.filters(), filters.excluded())) {
            map.forEach((key, values) -> {
                var dim = IntentBindings.resolveDimension(key, target.datasets(), model, scope);
                verifyVisible(dim, values, target, model, scope, queries);
            });
        }
    }

    /** 在同维多组 AND 求交前核对全部原始成员，避免凭空加值、漏选或把排除变成包含。 */
    private static void verifyMentions(
            String question,
            TargetCtx ctx,
            Map<String, List<String>> included,
            Map<String, List<String>> excluded) {
        var hits =
                new ArrayList<>(new SemanticSearch().mentions(ctx.model(), question, ctx.scope()));
        String lower = question.toLowerCase(Locale.ROOT);
        for (var map : List.of(included, excluded)) {
            map.forEach((key, values) -> {
                var dim = ctx.model().dimension(key).orElseThrow();
                for (String value : values) {
                    if (hits.stream()
                            .anyMatch(h ->
                                    h.kind() == Kind.DIMENSION_VALUE
                                            && h.key().equals(key)
                                            && h.value().equals(value))) {
                        continue;
                    }
                    if (!lower.contains(value.toLowerCase(Locale.ROOT))) {
                        throw new VerificationException("模型添加了原问题未指定的筛选成员");
                    }
                    hits.add(
                            new Hit(
                                    Kind.DIMENSION_VALUE,
                                    key,
                                    dim.name(),
                                    value,
                                    "value",
                                    value,
                                    true,
                                    1));
                }
            });
        }
        var names = hits.stream().filter(h -> h.kind() == Kind.DIMENSION_VALUE).toList();
        if (names.isEmpty()) {
            return;
        }
        var conditions =
                Conditions.read(
                        question,
                        question,
                        hits,
                        ctx.metrics().stream().map(Metric::key).toList(),
                        null,
                        null,
                        ctx.model(),
                        ctx.scope());
        for (var hit : names) {
            String dim = hit.key();
            String value = hit.value();
            boolean negative = conditions.excluded().getOrDefault(dim, List.of()).contains(value);
            var expected = negative ? excluded : included;
            var opposite = negative ? included : excluded;
            if (!expected.getOrDefault(dim, List.of()).contains(value)
                    || opposite.getOrDefault(dim, List.of()).contains(value)) {
                throw new VerificationException("原问题中的成员筛选缺失或包含排除关系不一致");
            }
        }
        var logic = Compound.or(question, included, hits, !excluded.isEmpty());
        if (logic == Compound.Or.UNCLEAR || (logic == Compound.Or.EITHER) != ctx.isOr()) {
            throw new VerificationException("原问题与模型的筛选连接关系不一致");
        }
    }

    private static @Nullable Dimension tryResolveDimension(
            String raw, List<Dataset> datasets, SemanticModel model, Scope scope) {
        try {
            return IntentBindings.resolveDimension(raw, datasets, model, scope);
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
                if (s.isEmpty() || item instanceof List<?> || item instanceof Map<?, ?>) {
                    throw new VerificationException("维度成员必须是非空的单个取值");
                }
                out.add(s);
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
}
