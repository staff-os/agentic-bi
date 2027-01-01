package io.staffos.agent.nlq;

import io.staffos.agent.nlq.IntentBindings.TargetDatasets;
import io.staffos.agent.nlq.IntentBindings.VerificationException;
import io.staffos.common.Scope;
import io.staffos.language.Vocabulary;
import io.staffos.query.QueryService;
import io.staffos.semantic.model.Dataset;
import io.staffos.semantic.model.Dataset.DatasetField;
import io.staffos.semantic.model.Dimension;
import io.staffos.semantic.model.Enums.SemanticType;
import io.staffos.semantic.model.Metric;
import io.staffos.semantic.model.SemanticModel;
import io.staffos.semantic.service.SemanticSearch;
import io.staffos.semantic.service.SemanticSearch.Kind;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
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
    private static final Vocabulary WORDS = Vocabulary.of("conditions");
    private static final Pattern CLAUSE = Pattern.compile("[,，;；。]|" + WORDS.rx("join.and"));
    private static final Pattern REPLACE = WORDS.pattern("edit.replace");
    private static final Pattern ROW = WORDS.pattern("scope.row");
    private static final Pattern OR = LanguageWindow.words(WORDS.rx("join.or"));
    private static final Pattern TOTAL = Pattern.compile(WORDS.rx("scope.total") + "|汇总|分组|求和");
    private static final Pattern GROUP =
            LanguageWindow.words(WORDS.rx("group.marker") + "|" + WORDS.rx("group.back"));
    private static final Pattern NEGATED =
            Pattern.compile(WORDS.rx("edit.negation") + "(?:再|去|请)?\\s*" + WORDS.rx("edit.drop"));
    private static final Pattern DROP_ALL_FILTERS =
            Pattern.compile("(?:(?:去掉|取消|移除)(?:所有|全部)的?|不限)(?:条件|筛选)");
    private static final String DROP = "(?:去掉|取消|移除|不限)(?:之前|刚才|原来)?的?(?:那个|这个)?";
    private static final Pattern DROP_TARGET = Pattern.compile(DROP);
    private static final Pattern DROP_END =
            Pattern.compile("(?:的?(?:筛选|条件|限制|过滤|门槛)|[，,。；;？?\\s]|$)");
    private static final Pattern DROP_HAVING_CUE =
            Pattern.compile(DROP + "(?:汇总后?|分组后?)?(?:门槛|阈值|限制|约束)");
    private static final Pattern DROP_ORDER_CUE =
            Pattern.compile(DROP + "(?:排名|前几|限制|约束)|全部显示|显示全部");
    private static final Pattern DROP_GROUP_CUE = Pattern.compile(DROP + "(?:分组|维度|拆分)|不分组|不按维度拆分");
    private static final Pattern DROP_DERIVED_CUE =
            Pattern.compile("(?:" + DROP + "|不看)(?:占比|比率|日均|连续)");

    private IntentFilterBinder() {}

    /** 取值证据缺失时禁止再走同一条未核验成员的规则查询。 */
    static final class NoMemberEvidence extends RuntimeException {}

    record BoundFilters(
            Map<String, List<String>> filters,
            Map<String, List<String>> excluded,
            List<Extra.RowLimit> rowLimits,
            boolean either) {}

    static BoundFilters bindAll(
            String question,
            @Nullable QuestionFrame previous,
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
        TargetCtx ctx = new TargetCtx(question, target, metrics, model, scope, queries, isOr);
        Map<String, List<String>> submitted = new LinkedHashMap<>();
        for (SemanticIntent.RowFilter rf : spec.rowFilters()) {
            bindOne(rf, ctx, filters, excluded, rowLimits, submitted);
        }
        if (isOr && (!excluded.isEmpty() || !rowLimits.isEmpty() || filters.size() != 2)) {
            throw new VerificationException("OR 筛选仅支持连接两个不同维度的正向成员条件，不能混用排除或单行数值条件");
        }
        verifyMentions(question, previous, ctx, submitted, excluded);
        verifyRows(ctx, previous, rowLimits, new ArrayList<>(spec.having()));
        return new BoundFilters(filters, excluded, rowLimits, isOr);
    }

    static boolean hasHavingDropCue(String question) {
        return DROP_HAVING_CUE.matcher(question).find();
    }

    static boolean hasOrderDropCue(String question) {
        return DROP_ORDER_CUE.matcher(question).find();
    }

    static boolean hasGroupDropCue(String question) {
        return DROP_GROUP_CUE.matcher(question).find();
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
        if (NEGATED.matcher(question).find()
                || prev.top() != null
                        && !prev.thresholds().isEmpty()
                        && hasHavingDropCue(question)
                        && hasOrderDropCue(question)) {
            throw new VerificationException("请明确要取消或保留的条件");
        }
        validateOrFollowUp(question, bound, prev, model);
        var filters =
                bound.either()
                        ? bound.filters()
                        : inheritMemberMap(
                                question, prev.filters(), bound, true, target, model, scope);
        var excluded =
                inheritMemberMap(question, prev.excluded(), bound, false, target, model, scope);
        List<Extra.RowLimit> rowLimits = new ArrayList<>(bound.rowLimits());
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
        return new BoundFilters(filters, excluded, rowLimits, either);
    }

    private static void validateOrFollowUp(
            String question, BoundFilters bound, QuestionFrame prev, SemanticModel model) {
        if (bound.either()
                && !(prev.extra().either() && prev.filters().equals(bound.filters()))
                && prev.filters().entrySet().stream()
                        .anyMatch(e ->
                                !isDimensionDropped(question, e.getKey(), e.getValue(), model))) {
            throw new VerificationException("上一轮筛选无法与新增 OR 条件同时保留");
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
        checkRemovalTargets(question, prev);
        for (Extra.RowLimit r : prev.extra().rows()) {
            boolean overridden =
                    incoming.stream()
                            .filter(n -> n.field().equals(r.field()))
                            .anyMatch(n -> replaces(question, r.op(), n.op()));
            if (!overridden && !isRowLimitDropped(question, r) && !rowLimits.contains(r)) {
                if (primary.field(r.field()).isEmpty()) {
                    throw new VerificationException("新数据集不支持上一轮单条记录条件");
                }
                rowLimits.add(r);
            }
        }
    }

    static boolean replaces(String text, String old, String next) {
        var numeric =
                CLAUSE.splitAsStream(text)
                        .filter(t ->
                                ConditionalLimits.ORDERED.matcher(t).find()
                                        || SpokenObservation.PRESENCE.matcher(t).find())
                        .toList();
        boolean change = numeric.stream().anyMatch(REPLACE.asPredicate());
        if (change && numeric.size() > 1) {
            throw new VerificationException("请分开说明要替换的门槛和要追加的其他条件");
        }
        if (!change && "is_null".equals(old) != "is_null".equals(next)) {
            throw new VerificationException("请明确是否替换原有判空或数值条件");
        }
        return change;
    }

    private static void checkRemovalTargets(String question, QuestionFrame prev) {
        Set<String> targets = new LinkedHashSet<>();
        var values =
                prev.extra().rows().stream()
                        .filter(r -> !"is_null".equals(r.op()))
                        .map(Extra.RowLimit::value);
        var totals = prev.thresholds().stream().map(Threshold::value);
        for (var n : java.util.stream.Stream.concat(values, totals).toList()) {
            String v = n.stripTrailingZeros().toPlainString();
            if (drops(question, v) && !targets.add(v)) {
                throw new VerificationException("多个条件使用同一数值，请指定要取消的字段");
            }
        }
    }

    private static Map<String, List<String>> inheritMemberMap(
            String question,
            Map<String, List<String>> source,
            BoundFilters bound,
            boolean inclusion,
            TargetDatasets target,
            SemanticModel model,
            Scope scope) {
        var dest = new LinkedHashMap<>(inclusion ? bound.filters() : bound.excluded());
        var opposite = inclusion ? bound.excluded() : bound.filters();
        for (var entry : source.entrySet()) {
            String dimKey = entry.getKey();
            var values = new ArrayList<>(dest.getOrDefault(dimKey, List.of()));
            values.addAll(opposite.getOrDefault(dimKey, List.of()));
            boolean replace =
                    CLAUSE.splitAsStream(question)
                            .filter(REPLACE.asPredicate())
                            .anyMatch(s -> values.stream().anyMatch(s::contains));
            if (isDimensionDropped(question, dimKey, entry.getValue(), model)
                    || replace && dest.containsKey(dimKey)) {
                continue;
            }
            if (tryResolveDimension(dimKey, target.datasets(), model, scope) == null) {
                throw new VerificationException("上一轮筛选无法在全部目标数据集上继续使用");
            }
            var retained = new ArrayList<>(entry.getValue());
            if (retained.removeAll(opposite.getOrDefault(dimKey, List.of())) && !replace) {
                if (!inclusion || retained.isEmpty()) {
                    throw new VerificationException("同一成员同时包含与排除，请明确要替换的条件");
                }
                // 对原有范围追加部分排除时保留原集合，以便后续取消排除。
                retained = new ArrayList<>(entry.getValue());
            }
            var added = dest.get(dimKey);
            if (added != null) {
                if (inclusion) {
                    if (!retained.containsAll(added)) {
                        throw new VerificationException("请明确是否要替换上轮的成员范围");
                    }
                    retained.retainAll(added);
                } else {
                    for (String v : added) {
                        addUnique(retained, v);
                    }
                }
            }
            if (!retained.isEmpty()) {
                dest.put(dimKey, retained);
            }
        }
        return dest;
    }

    private static boolean isDimensionDropped(
            String question, String dimKey, List<String> values, SemanticModel model) {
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
                || !"is_null".equals(limit.op())
                        && drops(question, limit.value().stripTrailingZeros().toPlainString());
    }

    private record TargetCtx(
            String question,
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
        DatasetField field = resolveDatasetField(rf.field(), ds, ctx);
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
        if (IntentCatalogContext.isFreeTextNote(dim.key(), dim.name())
                && !ctx.question().contains(dim.name())) {
            throw new VerificationException("原问题未明确指定备注字段");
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
            if (java.util.Collections.disjoint(existing, canonical)) {
                throw new VerificationException("维度 " + dim.name() + " 的多个 AND 条件没有交集，存在冲突");
            }
            verifyIntersection(ctx.question(), existing, canonical);
            existing.retainAll(canonical);
            return;
        }
        Map<String, List<String>> dest = negative ? excluded : filters;
        List<String> existing = dest.computeIfAbsent(dim.key(), k -> new ArrayList<>());
        canonical.forEach(v -> addUnique(existing, v));
    }

    /** 同维多选本来是并集。只有原句明确分成两组，且每组成员都相符，才允许求交。 */
    private static void verifyIntersection(
            String question, List<String> first, List<String> second) {
        var clauses = question.split("并且|而且|且", -1);
        if (clauses.length == 2) {
            var terms = new LinkedHashSet<>(first);
            terms.addAll(second);
            var left = terms.stream().filter(clauses[0]::contains).toList();
            var right = terms.stream().filter(clauses[1]::contains).toList();
            if (Set.copyOf(left).equals(Set.copyOf(first))
                    && Set.copyOf(right).equals(Set.copyOf(second))) {
                return;
            }
        }
        throw new VerificationException("多组成员筛选缺少逐组求交的依据");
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
        DatasetField field = resolveDatasetField(rf.field(), ds, ctx);
        if (field.semanticType() != SemanticType.MEASURE || field.calculated()) {
            throw new VerificationException("字段 " + field.key() + " 不能作为单条记录数值筛选条件");
        }
        BigDecimal value = parseFilterNumber(rf.value());
        String targetUnit = metricUnitForField(ctx, ds, field.key());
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

    /** 每个比较片段只核准一条同字段的筛选。省略字段的追问只能承接唯一的上一轮行条件。 */
    private static void verifyRows(
            TargetCtx ctx,
            @Nullable QuestionFrame previous,
            List<Extra.RowLimit> limits,
            List<SemanticIntent.HavingCondition> totals) {
        String question = ctx.question();
        var expression = COMPARISON.matcher(question);
        if ((!limits.isEmpty() || !totals.isEmpty()) && OR.matcher(question).find()) {
            throw new VerificationException("数值筛选暂不支持或关系");
        }
        var names = labels(ctx.target().datasets().getFirst(), ctx.model(), ctx.scope());
        var remaining = new ArrayList<>(limits);
        int start = 0;
        Boolean grouped =
                previous != null && !previous.dimensions().isEmpty() ? Boolean.TRUE : null;
        while (expression.find()) {
            String op = NumericComparison.resolve(expression.group(1), expression.group(5));
            if (op == null) {
                // 数字本身也可能是日期或排名，带方向的尾词则不能丢弃。
                if (expression.group(5) != null) {
                    throw new VerificationException("请明确数值条件的比较方向");
                }
                continue;
            }
            String prefix = question.substring(start, expression.start());
            start = expression.end();
            if (ROW.matcher(prefix).find()) {
                grouped = false;
            } else if (TOTAL.matcher(prefix).find() || GROUP.matcher(prefix).find()) {
                grouped = true;
            } else if (grouped == null) {
                if (!question.substring(start).stripLeading().startsWith("的")) {
                    throw new VerificationException("请明确门槛用于单条记录还是汇总结果");
                }
                grouped = false;
            }
            var value = new BigDecimal(expression.group(2));
            String unit =
                    Objects.toString(expression.group(3), "")
                            + Objects.toString(expression.group(4), "");
            if (grouped) {
                if (WORDS.pattern("ask.records").matcher(question.substring(start)).find()) {
                    throw new VerificationException("不能把记录数的行条件用作汇总门槛");
                }
                verifyGroupBound(ctx, totals, prefix, op, value, unit);
                continue;
            }
            String field = rowField(prefix, names, previous);
            var match =
                    remaining.stream()
                            .filter(r -> r.op().equals(op) && r.field().equals(field))
                            .filter(r ->
                                    convertUnitIfPresent(value, unit, r.unit()).compareTo(r.value())
                                            == 0)
                            .findFirst()
                            .orElseThrow(() -> new VerificationException("单条记录的字段、数值或比较方向与原文不一致"));
            remaining.remove(match);
        }
        if (!totals.isEmpty()) {
            throw new VerificationException("汇总门槛不能复用单条记录条件");
        }
        verifyPresence(question, previous, names, remaining);
    }

    private static void verifyGroupBound(
            TargetCtx ctx,
            List<SemanticIntent.HavingCondition> totals,
            String prefix,
            String op,
            BigDecimal value,
            String unit) {
        String label =
                TOTAL.matcher(prefix).replaceAll("").stripTrailing().toLowerCase(Locale.ROOT);
        var metrics =
                ctx.metrics().stream()
                        .filter(m ->
                                RecordLanguage.names(m).stream()
                                                .anyMatch(s ->
                                                        label.endsWith(s.toLowerCase(Locale.ROOT)))
                                        || label.endsWith(m.key().toLowerCase(Locale.ROOT)))
                        .toList();
        var fields = new LinkedHashSet<String>();
        String expected;
        if (metrics.isEmpty() && ctx.metrics().size() == 2 && label.matches(".*(?:比率|比值|比例)$")) {
            fields.add(QuestionFrame.RATIO_COLUMN);
            expected = "%";
        } else {
            if (metrics.isEmpty() && ctx.metrics().size() == 1 && label.endsWith("总额")) {
                metrics = ctx.metrics();
            }
            if (metrics.size() != 1) {
                throw new VerificationException("汇总门槛没有唯一指标");
            }
            var metric = metrics.getFirst();
            fields.add(metric.key());
            fields.addAll(RecordLanguage.names(metric));
            expected = SpokenMetrics.unit(metric);
        }
        var amount = convertUnitIfPresent(value, unit, expected);
        for (var it = totals.iterator(); it.hasNext(); ) {
            var h = it.next();
            if (op.equals(h.op())
                    && fields.contains(h.field())
                    && amount.compareTo(convertUnitIfPresent(h.value(), h.unit(), expected)) == 0) {
                it.remove();
                return;
            }
        }
        throw new VerificationException("汇总门槛与原文不一致");
    }

    private static void verifyPresence(
            String question,
            @Nullable QuestionFrame previous,
            Map<String, Set<DatasetField>> names,
            List<Extra.RowLimit> remaining) {
        var terms = SpokenObservation.PRESENCE.matcher(question);
        int start = 0;
        while (terms.find()) {
            var test = SpokenObservation.condition(question.substring(start, terms.end()));
            start = terms.end();
            if (test == null
                    || test.kind() == SpokenObservation.Kind.PRESENT
                    || question.startsWith("点", start)
                    || GROUP.matcher(test.field()).find() && !ROW.matcher(test.field()).find()) {
                throw new VerificationException("无法核实记录的空值或零值条件");
            }
            var field = rowField(test.field(), names, previous);
            var op = test.predicate(field).op();
            var found =
                    remaining.stream()
                            .filter(r ->
                                    field.equals(r.field())
                                            && r.op().equals(op)
                                            && r.value().signum() == 0)
                            .findFirst()
                            .orElseThrow(() -> new VerificationException("原问题中的判空或零值条件没有保留"));
            remaining.remove(found);
        }
        if (!remaining.isEmpty()) {
            throw new VerificationException("单条记录条件没有独立的字段和数值依据");
        }
    }

    private static String rowField(
            String prefix, Map<String, Set<DatasetField>> names, @Nullable QuestionFrame previous) {
        var text = prefix.stripTrailing().toLowerCase(Locale.ROOT);
        var label =
                names.keySet().stream()
                        .filter(text::endsWith)
                        .max(java.util.Comparator.comparingInt(String::length));
        if (label.isPresent() && names.get(label.get()).size() == 1) {
            return names.get(label.get()).iterator().next().key();
        }
        if (label.isEmpty()
                && previous != null
                && previous.extra().rows().size() == 1
                && text.matches(".*(?:单笔|单条|每笔|每条)")) {
            return previous.extra().rows().getFirst().field();
        }
        throw new VerificationException("单条记录条件缺少明确且唯一的字段");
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
            @Nullable QuestionFrame previous,
            TargetCtx ctx,
            Map<String, List<String>> included,
            Map<String, List<String>> excluded) {
        var sources = ctx.target().datasets().stream().map(Dataset::key).toList();
        var lookup =
                new EntityLookup(ctx.queries())
                        .within(question, ctx.model(), sources, ctx.scope(), Turn.NEW);
        if (lookup.clarify() != null) {
            throw new NoMemberEvidence();
        }
        var hits = new SemanticSearch().mentions(lookup.model(), question, ctx.scope());
        var names = hits.stream().filter(h -> h.kind() == Kind.DIMENSION_VALUE).toList();
        for (var submitted : List.of(included, excluded)) {
            submitted.forEach((key, values) -> {
                var dim = ctx.model().dimension(key).orElseThrow();
                for (String value : values) {
                    if (names.stream()
                            .noneMatch(h ->
                                    h.key().equals(key)
                                            && h.value().equals(value)
                                            && (h.matchedText().equalsIgnoreCase(value)
                                                    || dim.findValue(h.matchedText())
                                                            .isPresent()))) {
                        throw new VerificationException("模型添加了原问题未指定的筛选成员");
                    }
                }
            });
        }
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
            if (drops(question, value)) {
                if (!removed(previous, dim, value, included, excluded)) {
                    throw new VerificationException("取消目标与已有条件或提交条件不一致");
                }
                continue;
            }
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

    private static boolean removed(
            @Nullable QuestionFrame previous,
            String dimension,
            String value,
            Map<String, List<String>> included,
            Map<String, List<String>> excluded) {
        if (previous == null
                || included.getOrDefault(dimension, List.of()).contains(value)
                || excluded.getOrDefault(dimension, List.of()).contains(value)) {
            return false;
        }
        return previous.filters().getOrDefault(dimension, List.of()).contains(value)
                || previous.excluded().getOrDefault(dimension, List.of()).contains(value);
    }

    private static @Nullable Dimension tryResolveDimension(
            String raw, List<Dataset> datasets, SemanticModel model, Scope scope) {
        try {
            return IntentBindings.resolveDimension(raw, datasets, model, scope);
        } catch (VerificationException ignored) {
            return null;
        }
    }

    /** 模型字段名和原文中的字段称呼共用同一套当前表、当前权限的绑定。 */
    private static Map<String, Set<DatasetField>> labels(
            Dataset ds, SemanticModel model, Scope scope) {
        Map<String, Set<DatasetField>> names = new LinkedHashMap<>();
        for (var f : ds.fields()) {
            if (f.sensitivity() <= scope.clearance()) {
                label(names, f.key(), f);
                label(names, fieldDisplayName(f, model), f);
            }
        }
        for (var m : model.metrics()) {
            var c = IntentCatalogContext.defaultCaliber(model, m);
            var agg = c == null ? null : c.aggregation();
            if (agg != null
                    && ds.key().equals(c.dataset())
                    && SemanticSearch.queryable(model, m, scope)) {
                var field = ds.field(agg.field()).orElseThrow();
                label(names, m.key(), field);
                RecordLanguage.names(m).forEach(n -> label(names, n, field));
            }
        }
        return names;
    }

    private static void label(
            Map<String, Set<DatasetField>> names, String name, DatasetField field) {
        if (!name.isBlank()) {
            names.computeIfAbsent(name.toLowerCase(Locale.ROOT), k -> new LinkedHashSet<>())
                    .add(field);
        }
    }

    private static DatasetField resolveDatasetField(String raw, Dataset ds, TargetCtx ctx) {
        var candidates = labels(ds, ctx.model(), ctx.scope()).get(raw.toLowerCase(Locale.ROOT));
        if (candidates == null || candidates.size() != 1) {
            throw new VerificationException("数据集 " + ds.key() + " 中未找到授权字段: " + raw);
        }
        return candidates.iterator().next();
    }

    private static String metricUnitForField(TargetCtx ctx, Dataset ds, String key) {
        Set<String> units = new LinkedHashSet<>();
        for (var metric : ctx.model().metrics()) {
            var c = IntentCatalogContext.defaultCaliber(ctx.model(), metric);
            var agg = c == null ? null : c.aggregation();
            if (agg != null
                    && ds.key().equals(c.dataset())
                    && key.equals(agg.field())
                    && SemanticSearch.queryable(ctx.model(), metric, ctx.scope())) {
                units.add(SpokenMetrics.unit(metric));
            }
        }
        return units.size() == 1 ? units.iterator().next() : "";
    }

    private static String fieldDisplayName(DatasetField field, SemanticModel model) {
        String description = field.description();
        String dim = field.dimension();
        if (description != null && !description.isBlank()) {
            return description;
        }
        return dim == null
                ? field.key()
                : model.dimension(dim).map(Dimension::name).orElse(field.key());
    }

    private static List<String> extractStringValues(@Nullable Object value) {
        var values =
                value instanceof List<?> items ? items : java.util.Collections.singletonList(value);
        List<String> out = new ArrayList<>();
        for (Object item : values) {
            String s = Objects.toString(item, "").strip();
            if (s.isEmpty() || item instanceof List<?> || item instanceof Map<?, ?>) {
                throw new VerificationException("维度成员必须是非空的单个取值");
            }
            out.add(s);
        }
        return out;
    }

    private static BigDecimal parseFilterNumber(@Nullable Object value) {
        try {
            return new BigDecimal(Objects.toString(value, "").strip());
        } catch (NumberFormatException ex) {
            throw new VerificationException("数值筛选条件的值不是有效数字");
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
