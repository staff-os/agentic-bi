package io.staffos.agent;

import static io.staffos.agent.EditClauses.clean;

import io.staffos.agent.nlq.Day;
import io.staffos.agent.nlq.EditPeriod;
import io.staffos.agent.nlq.EditedDivision;
import io.staffos.agent.nlq.SpokenOrder;
import io.staffos.common.Scope;
import io.staffos.language.Vocabulary;
import io.staffos.query.QueryService;
import io.staffos.query.protocol.FilterNode;
import io.staffos.query.protocol.SemanticQuery;
import io.staffos.query.protocol.SemanticQuery.DimensionRef;
import io.staffos.query.protocol.TimeSpec;
import io.staffos.semantic.model.Dataset;
import io.staffos.semantic.model.Dimension;
import io.staffos.semantic.model.Enums;
import io.staffos.semantic.model.SemanticModel;
import io.staffos.semantic.service.SemanticSearch;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/** 在完整查询上应用明确的追问操作。所有修改只存在于本轮副本，任何一项不明确则整轮停止。 */
final class QueryEdits {
    private static final Vocabulary LEXICON = Vocabulary.of("edit");

    private static final Pattern FILTER =
            Pattern.compile(LEXICON.expand("^({{filter.edit}})(.+)$"));
    private static final Pattern CLEAR = Pattern.compile("^(?:取消|删除|清除|去掉)(排序|排名|分组|同比|对比)$");
    private static final Pattern BOOLEAN =
            Pattern.compile(
                    "^(?:新增条件|限定|筛选|只看|同时满足)?(.+?(?:等于|为|是|=).+?)(或者|或|且)(.+?(?:等于|为|是|=).+)$");
    private static final Pattern CHANGE =
            Pattern.compile(LEXICON.expand("^(.{1,25}?)(?:{{replace.action}})(.+)$"));
    private static final Pattern TOP =
            Pattern.compile("^只(?:看|保留|取)(?:第[一1]名|前([1-9][0-9]{0,2})名?)$");
    private static final Pattern VALUE = Pattern.compile("^(.{1,25}?)(?:等于|是|为|=)(.+)$");
    private static final Pattern REMOVE =
            Pattern.compile("^(?:删除|去掉|取消|清除)(.{1,25}?)(?:的)?(?:筛选|限制|限定|条件)$");
    private static final Pattern GROUP =
            Pattern.compile("^(再|增加|改为|改成|只)?按(.{1,25}?)(?:分组|拆分|看|统计|汇总)?$");
    private static final Pattern ROW =
            Pattern.compile(
                    LEXICON.expand(
                            "^(?:只看|筛选|再加)?(?:单笔|每笔|单条|每条)(.{1,26}?)({{filter.threshold}}|>=|<=|>|<)([0-9]{1,12}(?:\\.[0-9]{1,6})?)([^0-9]{0,8}?)的?$"));
    private final Dataset ds;
    private final SemanticModel model;
    private final QueryService queries;
    private final Scope scope;
    private final SemanticQuery original;
    private final List<SemanticQuery.MetricRef> metrics;
    private List<SemanticQuery.Derived> derived;
    private final List<FilterNode> clauses = new ArrayList<>();
    private final List<DimensionRef> groups;
    private final Set<String> touched = new java.util.HashSet<>();
    private TimeSpec time;
    private List<SemanticQuery.OrderBy> order;
    private @Nullable Integer limit;

    QueryEdits(
            SemanticQuery q, Dataset ds, SemanticModel model, QueryService queries, Scope scope) {
        this.original = q;
        metrics = new ArrayList<>(q.metrics());
        derived = q.derived();
        this.ds = ds;
        this.model = model;
        this.queries = queries;
        this.scope = scope;
        this.time = q.time();
        order = q.orderBy();
        limit = q.limit();
        groups = new ArrayList<>(q.dimensions());
        var tree = q.filters();
        if (tree != null) {
            var children = tree.and();
            clauses.addAll(children == null ? List.of(tree) : children);
        }
    }

    static boolean explicit(String text) {
        return EditLanguage.operation(clean(text))
                || PresenceEdit.parse(clean(text).split("[，,；;]", 2)[0]) != null
                || REMOVE.matcher(text).matches()
                || CLEAR.matcher(clean(text)).matches()
                || text.matches("^(?:新增条件|限定|筛选|只看).+(?:或|且).+(?:为|是|=).+")
                || EditLanguage.extended(clean(text))
                || text.matches("^再限定.+(?:等于|为|是|=).+")
                || (text.startsWith("再") && SpokenOrder.direction(text) != null)
                || CHANGE.matcher(text).matches()
                || ROW.matcher(text).matches()
                || text.matches("^(?:只看|排除|去掉|不含|新增条件|再加上?|筛选|限定).+(?:等于|为|是|=).+")
                || text.matches("^再按.+(?:分组|拆分|统计|汇总)$");
    }

    static boolean command(String text) {
        String first = EditClauses.split(clean(text), 2)[0];
        return GROUP.matcher(first).matches()
                || FILTER.matcher(first).matches()
                || first.matches("同比|(?:和|与)?去年同期(?:比|对比|比较)?")
                || EditPeriod.command(first);
    }

    @Nullable SemanticQuery apply(String text) {
        if (time == null
                || time.allRecords()
                || original.detailRows()
                || text.length() > 180
                || EditIntent.unsupported(text)) {
            return null;
        }
        if (EditRanking.remove(clean(text))) {
            return one(clean(text)) ? build() : null;
        }
        String expanded = EditClauses.expand(clean(text), original, members(), isAverage());
        if (expanded == null) {
            return null;
        }
        var words = EditClauses.split(expanded, -1);
        if (words.length > 6) {
            return null;
        }
        for (String word : words) {
            if (!one(word.strip())) {
                return null;
            }
        }
        return build();
    }

    private SemanticQuery build() {
        return original.edit()
                .metrics(metrics)
                .derived(derived)
                .dimensions(groups)
                .filters(
                        clauses.isEmpty()
                                ? null
                                : clauses.size() == 1
                                        ? clauses.getFirst()
                                        : FilterNode.and(clauses))
                .time(time)
                .orderBy(order)
                .limit(limit)
                .build();
    }

    private boolean one(String word) {
        var presence = PresenceEdit.parse(word);
        if (presence != null && !statusValue(presence)) {
            return applyPresence(presence);
        }
        if (EditRanking.oneOfCurrent(word)) {
            return !groups.isEmpty() && order.size() == 1 && takeTop(null);
        }
        if (EditRanking.remove(word)) {
            var keep = EditRanking.fullOrder(word, order, limit);
            if (keep == null || !touched.add("limit") || !touched.add("order")) {
                return false;
            }
            order = keep;
            limit = null;
            return true;
        }
        return normalized(EditLanguage.normalize(word));
    }

    private boolean normalized(String word) {
        if (EditRanking.durationOrder(word)) {
            return rankDuration(word);
        }
        if (EditPeriod.command(word)) {
            return applyClause(word);
        }
        if (word.matches(
                LEXICON.expand(
                        "^(?:{{reset.dimension}})(?:[和与、](?:{{reset.dimension}}))*(?:都|均)?(?:保持)?不变$"))) {
            return java.util.Arrays.stream(word.split("[和与、]")).allMatch(this::preserve);
        }
        if (word.equals("反转排序")
                || EditLanguage.EXTREME.matcher(word).matches() && !TOP.matcher(word).matches()
                || EditLanguage.REPEAT.matcher(word).matches()) {
            return selection(word);
        }
        if (word.matches("^(?:改为|改成|再)?按.+(?:分别)?计算(?:平均值|均值)$")) {
            if (!isAverage()) {
                return false;
            }
            word = word.replaceFirst("(?:分别)?计算(?:平均值|均值)$", "分组");
        }
        if (word.startsWith("移除分组") || word.startsWith("移除限制")) {
            return removeNamed(word.substring(4), word.startsWith("移除分组"));
        }
        if (word.matches(LEXICON.expand("(?:{{reset.preserve}})(?:都)?(?:保持)?不[变动]"))) {
            return !touched.isEmpty();
        }
        if (word.startsWith("保留") && word.endsWith("分组")) {
            var kept = dimension(word.substring(2, word.length() - 2));
            return kept != null
                    && !touched.isEmpty()
                    && groups.size() == 1
                    && groups.getFirst().dimension().equals(kept.key());
        }
        return changeSlot(word);
    }

    private boolean rankDuration(String word) {
        String normalized = EditRanking.duration(word, metrics, derived, time, model, ds);
        return normalized != null && rank(normalized);
    }

    private boolean applyPresence(PresenceEdit edit) {
        if (edit.field().isBlank()
                && edit.prior() == null
                && !edit.action().equals("取消")
                && resolve(null, List.of(edit.state())) != null) {
            // 既能表示改变判空方向，又可能是同名状态值，两种解释都不能替用户选。
            return false;
        }
        return edit.apply(ds, model, scope, clauses, touched);
    }

    /** 已登记等词也可能是状态取值。显式点名维度时按成员核对，不得自动改成判空。 */
    private boolean statusValue(PresenceEdit intent) {
        if (intent.prior() != null || intent.action().equals("取消")) {
            return false;
        }
        var field = intent.field();
        if (field.isBlank()) {
            return clauses.stream()
                    .flatMap(c -> c.leaves().stream())
                    .noneMatch(f -> "is_null".equals(f.op()));
        }
        String dimension = field.replaceFirst("(?:等于|是|为|=)$", "");
        return !field.equals(dimension) && dimension(dimension) != null;
    }

    private boolean changeSlot(String word) {
        if (word.endsWith("不变") && !word.matches("(分子|分母)(?:保持)?不变")) {
            return unchangedDimension(word);
        }
        return changeTarget(word);
    }

    private boolean unchangedDimension(String word) {
        if (touched.isEmpty()) {
            return false;
        }
        var d = dimension(word.replaceFirst("(?:的)?(?:筛选|条件|限制|限定)?(?:保持)?不变$", ""));
        if (d == null || touched.contains("dim:" + d.key())) {
            return false;
        }
        return clauses.stream()
                        .anyMatch(n -> n.leaves().stream().anyMatch(f -> d.key().equals(f.field())))
                || !touched.contains("group")
                        && groups.stream().anyMatch(g -> g.dimension().equals(d.key()));
    }

    private boolean changeTarget(String word) {
        if (EditedDivision.command(word)) {
            return replaceFormula(word);
        }
        var keep = Pattern.compile("^(?:只看|只取|只保留|仅看)(.+)$").matcher(word);
        if (keep.matches() && matchesMetric(keep.group(1))) {
            return keepMetric(keep.group(1));
        }
        var side = RatioEdit.parse(word);
        if (side != null) {
            if (!touched.add("metric")) {
                return false;
            }
            var changed = side.apply(original, metrics, model, scope, ds.key());
            if (changed == null) {
                return false;
            }
            derived = List.of(changed);
            return true;
        }
        if (word.matches("(?:分子|分母)(?:保持)?不变")) {
            int index = word.startsWith("分子") ? 0 : 1;
            return RatioEdit.simple(original)
                    && !touched.isEmpty()
                    && metrics.get(index).equals(original.metrics().get(index));
        }
        var edit = EditLanguage.metric(word);
        if (edit != null) {
            if (edit.name() != null
                    && (edit.index() >= 0 || word.contains("指标"))
                    && !matchesMetric(edit.name())) {
                return false;
            }
            return metric(edit);
        }
        var direct = Pattern.compile("^(?:换成|换为|改为|改成)(?!按)(.+)$").matcher(word);
        if (direct.matches() && matchesMetric(direct.group(1))) {
            return metric(new EditLanguage.MetricEdit(-1, direct.group(1)));
        }
        if (word.startsWith("换成") || word.startsWith("换为")) {
            word = "改为" + word.substring(2);
        }
        return applyClause(word);
    }

    private boolean keepMetric(String name) {
        if (metrics.size() == 1) {
            return metric(new EditLanguage.MetricEdit(-1, name));
        }
        String key = matchingMetrics(name).getFirst().key();
        var selected = metrics.stream().filter(m -> m.metric().equals(key)).toList();
        return selected.size() == 1
                && metric(new EditLanguage.MetricEdit(metrics.indexOf(selected.getFirst()), null));
    }

    private boolean replaceFormula(String word) {
        if (!(EditLanguage.replaceable(original) || RatioEdit.replaceableFormula(original))
                || !touched.add("metric")
                || !order.isEmpty()
                || limit != null
                || metrics.size() > 2
                || !time.compare().isEmpty()) {
            return false;
        }
        var formula = EditedDivision.resolve(word, model, scope, ds.key());
        if (formula == null) {
            return false;
        }
        String timeRole =
                model.caliber(
                                model.metric(metrics.getFirst().metric())
                                        .orElseThrow()
                                        .defaultCaliber())
                        .orElseThrow()
                        .timeField();
        for (var ref : formula.metrics()) {
            var metric = model.metric(ref.metric()).orElseThrow();
            if (!java.util.Objects.equals(
                    timeRole, model.caliber(metric.defaultCaliber()).orElseThrow().timeField())) {
                return false;
            }
        }
        metrics.clear();
        metrics.addAll(formula.metrics());
        derived = formula.derived();
        return true;
    }

    private boolean preserve(String text) {
        if (touched.isEmpty()) {
            return false;
        }
        return switch (text.substring(0, 2)) {
            case "时间", "日期" -> java.util.Objects.equals(original.time(), time);
            case "指标" -> original.metrics().equals(metrics);
            case "分组" -> original.dimensions().equals(groups);
            case "排序" ->
                    original.orderBy().equals(order)
                            && java.util.Objects.equals(original.limit(), limit);
            default ->
                    touched.stream().noneMatch(t -> t.startsWith("dim:") || t.startsWith("field:"));
        };
    }

    private boolean matchesMetric(String name) {
        return matchingMetrics(name).size() == 1;
    }

    private List<io.staffos.semantic.model.Metric> matchingMetrics(String name) {
        var candidates =
                model.metrics().stream()
                        .filter(m ->
                                SemanticSearch.queryable(model, m, scope)
                                        && model.datasetsOf(m.key()).equals(List.of(ds.key())))
                        .toList();
        return EditClauses.named(name, candidates, model);
    }

    private boolean isAverage() {
        if (metrics.size() != 1 || !original.derived().isEmpty()) {
            return false;
        }
        var ref = metrics.getFirst();
        var projection = ref.projection();
        if (projection != null) {
            return projection.operation().equals("average");
        }
        var metric = model.metric(ref.metric()).orElseThrow();
        var agg = model.caliber(metric.defaultCaliber()).orElseThrow().aggregation();
        return agg != null && agg.fn() == Enums.AggFunction.AVG;
    }

    /** 排名变更沿用原计算范围。出现新的指标或分组名必须与本轮实际绑定一致。 */
    private boolean selection(String word) {
        if (groups.size() != 1
                || (metrics.size() != 1 || !original.derived().isEmpty()) && !word.equals("反转排序")
                || !time.compare().isEmpty()) {
            return false;
        }
        if (word.equals("反转排序")) {
            if (order.size() != 1 || !touched.add("reverse")) {
                return false;
            }
            var by = order.getFirst();
            order = List.of(new SemanticQuery.OrderBy(by.field(), !by.desc()));
            return true;
        }
        var repeat = EditLanguage.REPEAT.matcher(word);
        if (repeat.matches()) {
            if (order.size() != 1 || !touched.add("limit") || !applyClause(repeat.group(1))) {
                return false;
            }
            limit = EditLanguage.number(repeat.group(2));
            return true;
        }
        return extreme(word);
    }

    private boolean extreme(String word) {
        var rank = EditLanguage.EXTREME.matcher(word);
        if (!rank.matches() || !touched.add("order") || !touched.add("limit")) {
            return false;
        }
        var ref = metrics.getFirst();
        if (!rank.group(1).isEmpty()
                && (ref.projection() != null
                        || !namesMetric(rank.group(1), model.metric(ref.metric()).orElseThrow()))) {
            return false;
        }
        if (!rank.group(4).isEmpty()) {
            var d = dimension(rank.group(4));
            if (d == null || !groups.getFirst().dimension().equals(d.key())) {
                return false;
            }
        }
        boolean desc = Set.of("最高", "最多", "前").contains(rank.group(2));
        if (touched.contains("reverse") && order.getFirst().desc() != desc) {
            return false;
        }
        var key = ref.projection() == null ? ref.metric() : SemanticQuery.Projection.COLUMN;
        order = List.of(new SemanticQuery.OrderBy(key, desc));
        limit = EditLanguage.number(rank.group(3));
        return true;
    }

    private boolean applyClause(String word) {
        var reset = CLEAR.matcher(word);
        if (reset.matches()) {
            return clear(reset.group(1));
        }
        var booleanGroup = BOOLEAN.matcher(word);
        if (booleanGroup.matches()) {
            return combined(booleanGroup.group(1), booleanGroup.group(2), booleanGroup.group(3));
        }
        if (EditPeriod.command(word)) {
            var range = EditPeriod.read(word, Day.of(queries, scope));
            var prior = time.range();
            if (range == null
                    || !touched.add("time")
                    || prior != null && prior.lastYear() != null) {
                return false;
            }
            return changePeriod(range);
        }
        if (SpokenOrder.direction(word) != null || TOP.matcher(word).matches()) {
            return rank(word);
        }
        return clause(word.replaceFirst("^再限定", "限定"));
    }

    private boolean changePeriod(TimeSpec.TimeRange range) {
        var comparisons = EditPeriod.comparisons(range, time.compare(), Day.of(queries, scope));
        if (comparisons == null
                || !comparisons.equals(time.compare())
                        && (original.having() != null || !order.isEmpty())) {
            return false;
        }
        time =
                new TimeSpec(
                        time.field(),
                        time.grain(),
                        range,
                        comparisons,
                        time.timezone(),
                        time.calendar(),
                        time.days());
        return true;
    }

    private boolean metric(EditLanguage.MetricEdit edit) {
        String term = edit.name();
        if (term != null && EditPeriod.command(term)) {
            return applyClause(term);
        }
        if (term == null) {
            if (edit.index() < 0
                    || edit.index() >= metrics.size()
                    || !EditLanguage.replaceable(original)
                    || !touched.add("metric")) {
                return false;
            }
            var keep = metrics.get(edit.index());
            metrics.clear();
            metrics.add(keep);
            return true;
        }
        var value = term.replaceFirst("的$", "");
        var matches = matchingMetrics(value);
        if (matches.isEmpty() && edit.index() < 0) {
            return !EditIntent.namesMetric("看" + value, model, scope) && filter("只看", null, value);
        }
        if (matches.size() != 1
                || metrics.stream().anyMatch(m -> m.metric().equals(matches.getFirst().key()))) {
            return false;
        }
        return replaceMetric(edit.index(), matches.getFirst());
    }

    private boolean replaceMetric(int position, io.staffos.semantic.model.Metric replacement) {
        if (!EditLanguage.replaceable(original)
                || !touched.add("metric")
                || position >= metrics.size()
                || position < 0 && metrics.size() != 1) {
            return false;
        }
        int index = position < 0 ? 0 : position;
        var old = model.metric(metrics.get(index).metric()).orElseThrow();
        var before = model.caliber(old.defaultCaliber()).orElseThrow();
        var after = model.caliber(replacement.defaultCaliber()).orElseThrow();
        if (!java.util.Objects.equals(before.timeField(), after.timeField())
                || before.isComposite()
                || after.isComposite()) {
            return false;
        }
        if (!order.isEmpty()) {
            var sorted = order.getFirst();
            var first = before.aggregation();
            var next = after.aggregation();
            if (order.size() != 1
                    || !old.key().equals(sorted.field())
                    || old.unit().isBlank()
                    || !old.unit().equals(replacement.unit())
                    || first == null
                    || next == null
                    || first.fn() != next.fn()) {
                return false;
            }
            order = List.of(new SemanticQuery.OrderBy(replacement.key(), sorted.desc()));
        }
        metrics.set(index, SemanticQuery.MetricRef.of(replacement.key()));
        return true;
    }

    private boolean removeNamed(String label, boolean group) {
        var d = dimension(label);
        if (group) {
            return d != null
                    && limit == null
                    && original.having() == null
                    && touched.add("group")
                    && groups.removeIf(g -> g.dimension().equals(d.key()));
        }
        var current =
                clauses.stream()
                        .filter(f -> "eq".equals(f.op()) && label.equals(f.value()))
                        .toList();
        if (d != null) {
            return current.isEmpty()
                    && touch(d.key())
                    && clauses.removeIf(c -> d.key().equals(c.field()));
        }
        if (current.size() != 1) {
            return false;
        }
        var existing = current.getFirst();
        return touch(java.util.Objects.requireNonNull(existing.field()))
                && clauses.remove(existing);
    }

    /** 新的布尔子树整体追加到已有条件下，不把“或”展开成彼此独立的限制。 */
    private boolean combined(String left, String join, String right) {
        List<FilterNode> branches = new ArrayList<>();
        for (String side : List.of(left, right)) {
            var equal = VALUE.matcher(side);
            if (!equal.matches() || side.matches(".*(?:或|且|不等于|不是).*")) {
                return false;
            }
            String value = equal.group(2);
            var d = resolve(equal.group(1), List.of(value));
            if (d == null
                    || !touch(d.key())
                    || clauses.stream().anyMatch(n -> d.key().equals(n.field()))) {
                return false;
            }
            branches.add(FilterNode.leaf(d.key(), "eq", d.normalize(value)));
        }
        if (join.equals("且")) {
            clauses.addAll(branches);
        } else {
            clauses.add(FilterNode.or(List.copyOf(branches)));
        }
        return true;
    }

    private boolean clear(String slot) {
        if ("分组".equals(slot)) {
            if (groups.isEmpty()
                    || limit != null
                    || original.having() != null
                    || !order.isEmpty() && (time.grain() != null || !touched.add("order"))
                    || !touched.add("group")) {
                return false;
            }
            groups.clear();
            order = List.of();
            return true;
        }
        if ("排名".equals(slot) || "排序".equals(slot)) {
            if (order.isEmpty() || !touched.add("order") || !touched.add("limit")) {
                return false;
            }
            order = List.of();
            limit = null;
            return true;
        }
        if (time.compare().isEmpty()
                || !touched.add("compare")
                || original.having() != null
                || !order.isEmpty()
                || "同比".equals(slot) && !time.compare().equals(List.of("yoy"))) {
            return false;
        }
        time =
                new TimeSpec(
                        time.field(),
                        time.grain(),
                        time.range(),
                        List.of(),
                        time.timezone(),
                        time.calendar(),
                        time.days());
        return true;
    }

    private boolean clause(String word) {
        if (word.matches("同比|(?:和|与)?去年同期(?:比|对比|比较)?")) {
            if (!touched.add("compare")
                    || !time.compare().isEmpty()
                    || time.days() != null
                    || time.grain() != null) {
                return false;
            }
            time =
                    new TimeSpec(
                            time.field(),
                            null,
                            time.range(),
                            List.of("yoy"),
                            time.timezone(),
                            time.calendar());
            return true;
        }
        var group = GROUP.matcher(word);
        if (group.matches()) {
            return group(group);
        }
        var remove = REMOVE.matcher(word);
        if (remove.matches()) {
            var d = dimension(remove.group(1));
            return d != null && touch(d.key()) && clauses.removeIf(c -> d.key().equals(c.field()));
        }
        var row = ROW.matcher(word);
        if (row.matches()) {
            return row(row);
        }
        var operation = FILTER.matcher(word);
        if (operation.matches()) {
            var term = operation.group(2).replaceFirst("的(?:部分|结果|记录)?$", "");
            var named = VALUE.matcher(term);
            return named.matches()
                    ? filter(operation.group(1), named.group(1), named.group(2))
                    : filter(operation.group(1), null, term);
        }
        var change = CHANGE.matcher(word.replaceFirst("^(?:把|将)", ""));
        return change.matches() && change(change.group(1), change.group(2));
    }

    /** 只有原分组和目标分组都唯一可见时，才在原来的位置替换，不改变其他分组。 */
    private boolean change(String previous, String next) {
        var before = dimension(previous);
        var after = dimension(next);
        if (after == null) {
            if (before == null) {
                if (metrics.size() == 1
                        && namesMetric(
                                previous, model.metric(metrics.getFirst().metric()).orElseThrow())
                        && matchesMetric(next)) {
                    return metric(new EditLanguage.MetricEdit(-1, next));
                }
                return members().replaceOne(previous, next);
            }
            return filter("替换", previous, next);
        }
        if (before == null
                || limit != null
                || original.having() != null
                || !touched.add("group")
                || groups.stream().anyMatch(g -> g.dimension().equals(after.key()))
                || clauses.stream()
                        .flatMap(c -> c.leaves().stream())
                        .anyMatch(f -> before.key().equals(f.field()))) {
            return false;
        }
        for (int i = 0; i < groups.size(); i++) {
            if (groups.get(i).dimension().equals(before.key())) {
                groups.set(i, DimensionRef.of(after.key()));
                return true;
            }
        }
        return false;
    }

    /** 只在已有单一排序依据时截取前若干项。重新排序必须明确作用于唯一的结果。 */
    private boolean rank(String word) {
        if (groups.isEmpty() || !time.compare().isEmpty()) {
            return false;
        }
        var top = TOP.matcher(word);
        if (top.matches()) {
            return takeTop(top.group(1));
        }
        if (!touched.add("order")) {
            return false;
        }
        var target = SpokenOrder.withoutDirection(word).replaceFirst("^(?:再)?(?:把|将|按)?", "");
        // 只有唯一计算列才能解释“按结果”，不能把分子或分母作为排序依据。
        if (!derived.isEmpty()) {
            if (derived.size() != 1 || !target.matches("计算结果|结果|比值|")) {
                return false;
            }
            var result = derived.getFirst();
            if (!result.expr().startsWith("ratio(") && !target.endsWith("结果")) {
                return false;
            }
            order =
                    List.of(
                            new SemanticQuery.OrderBy(
                                    result.name(),
                                    Boolean.FALSE.equals(SpokenOrder.direction(word))));
            return true;
        }
        if (metrics.size() != 1) {
            return false;
        }
        var ref = metrics.getFirst();
        var m = model.metric(ref.metric()).orElseThrow();
        if (!target.isBlank()
                && !target.equals("结果")
                && (ref.projection() != null || !namesMetric(target, m))) {
            return false;
        }
        String key = ref.projection() == null ? ref.metric() : SemanticQuery.Projection.COLUMN;
        order =
                List.of(
                        new SemanticQuery.OrderBy(
                                key, Boolean.FALSE.equals(SpokenOrder.direction(word))));
        return true;
    }

    private boolean takeTop(@Nullable String number) {
        if (order.isEmpty() && !defaultRanking() || order.size() != 1 || !touched.add("limit")) {
            return false;
        }
        limit = number == null ? 1 : Integer.parseInt(number);
        return true;
    }

    private boolean defaultRanking() {
        if (groups.size() != 1 || time.grain() != null || !touched.add("order")) {
            return false;
        }
        String key;
        if (derived.size() == 1) {
            key = derived.getFirst().name();
        } else if (metrics.size() == 1 && derived.isEmpty()) {
            var ref = metrics.getFirst();
            key = ref.projection() == null ? ref.metric() : SemanticQuery.Projection.COLUMN;
        } else {
            return false;
        }
        order = List.of(new SemanticQuery.OrderBy(key, true));
        return true;
    }

    private static boolean namesMetric(String target, io.staffos.semantic.model.Metric metric) {
        return target.equals(metric.name())
                || metric.synonyms().contains(target)
                || target.equals("金额") && Set.of("元", "CNY", "人民币").contains(metric.unit());
    }

    private boolean group(java.util.regex.Matcher group) {
        if (limit != null || original.having() != null || !touched.add("group")) {
            return false;
        }
        boolean append = "再".equals(group.group(1)) || "增加".equals(group.group(1));
        if (!append && groups.size() > 1 && !"只".equals(group.group(1))) {
            return false;
        }
        if (!append) {
            groups.clear();
        }
        for (String label : group.group(2).split("和|与|、", -1)) {
            var d = dimension(label);
            if (d == null || groups.stream().anyMatch(g -> g.dimension().equals(d.key()))) {
                return false;
            }
            groups.add(DimensionRef.of(d.key()));
        }
        return true;
    }

    private boolean row(java.util.regex.Matcher row) {
        String name = row.group(1);
        var matches =
                model.metrics().stream()
                        .filter(m -> m.name().equals(name) || m.synonyms().contains(name))
                        .filter(m ->
                                SemanticSearch.queryable(model, m, scope)
                                        && model.datasetsOf(m.key()).equals(List.of(ds.key())))
                        .filter(m -> row.group(4).isEmpty() || row.group(4).equals(m.unit()))
                        .toList();
        if (matches.size() != 1) {
            return false;
        }
        var caliber = model.caliber(matches.getFirst().defaultCaliber()).orElseThrow();
        var agg = caliber.aggregation();
        if (agg == null || agg.fn() != Enums.AggFunction.SUM || !caliber.filters().isEmpty()) {
            return false;
        }
        var field = ds.field(agg.field()).orElse(null);
        if (field == null
                || field.sensitivity() != 0
                || field.calculated()
                || field.semanticType() != Enums.SemanticType.MEASURE) {
            return false;
        }
        String op =
                switch (row.group(2)) {
                    case "大于", "超过", ">" -> "gt";
                    case "不低于", ">=" -> "gte";
                    case "不超过", "<=" -> "lte";
                    default -> "lt";
                };
        clauses.add(FilterNode.leaf(field.key(), op, new BigDecimal(row.group(3))));
        return true;
    }

    private EditMembers members() {
        return new EditMembers(ds, model, queries, scope, clauses, touched);
    }

    private @Nullable Dimension dimension(String name) {
        return members().dimension(name);
    }

    private boolean touch(String key) {
        return members().touch(key);
    }

    private boolean filter(String action, @Nullable String label, String term) {
        return members().filter(action, label, term);
    }

    private @Nullable Dimension resolve(@Nullable String label, List<String> values) {
        return members().resolve(label, values);
    }
}
