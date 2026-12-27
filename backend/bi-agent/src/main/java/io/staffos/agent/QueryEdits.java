package io.staffos.agent;

import io.staffos.agent.nlq.SpokenOrder;
import io.staffos.common.Scope;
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
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/** 在完整查询上应用明确的追问操作。所有修改只存在于本轮副本，任何一项不明确则整轮停止。 */
final class QueryEdits {
    private static final Pattern FILTER =
            Pattern.compile("^(只看|只保留|限定|新增条件|排除|去掉|不含|再加上|再加|筛选|改为|改成|同时满足)(.+)$");
    private static final Pattern CLEAR = Pattern.compile("^(?:取消|删除|清除|去掉)(排序|排名|分组|同比|对比)$");
    private static final Pattern BOOLEAN =
            Pattern.compile(
                    "^(?:新增条件|限定|筛选|只看|同时满足)?(.+?(?:等于|为|是|=).+?)(或者|或|且)(.+?(?:等于|为|是|=).+)$");
    private static final Pattern CHANGE = Pattern.compile("^(.{1,25}?)(?:改成|改为|换成)(.+)$");
    private static final Pattern DATE =
            Pattern.compile("^(?:时间|日期|统计时间|时间范围)(?:往前|向前)?(?:改为|换为|用|换成|改成|调整到)(.{1,6})$");
    private static final Pattern TOP =
            Pattern.compile("^只(?:看|保留|取)(?:第[一1]名|前([1-9][0-9]{0,2})名?)$");
    private static final Pattern VALUE = Pattern.compile("^(.{1,25}?)(?:等于|是|为|=)(.+)$");
    private static final Pattern REMOVE =
            Pattern.compile("^(?:删除|去掉|取消|清除)(.{1,25}?)(?:的)?(?:筛选|限制|条件)$");
    private static final Pattern GROUP =
            Pattern.compile("^(再|增加|改为|改成)?按(.{1,25}?)(?:分组|拆分|看|统计|汇总)?$");
    private static final Pattern ROW =
            Pattern.compile(
                    "^(?:只看|筛选|再加)?(?:单笔|每笔|单条|每条)(.{1,26}?)(不低于|不超过|大于|超过|小于|低于|>=|<=|>|<)([0-9]{1,12}(?:\\.[0-9]{1,6})?)([^0-9]{0,8}?)的?$");
    private static final Map<String, String> PERIODS =
            Map.of(
                    "今天",
                    "today",
                    "昨天",
                    "yesterday",
                    "本周",
                    "this_week",
                    "上周",
                    "last_week",
                    "本月",
                    "this_month",
                    "上月",
                    "last_month",
                    "上个月",
                    "last_month");

    private final Dataset ds;
    private final SemanticModel model;
    private final QueryService queries;
    private final Scope scope;
    private final SemanticQuery original;
    private final List<SemanticQuery.MetricRef> metrics;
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
                || REMOVE.matcher(text).matches()
                || CLEAR.matcher(clean(text)).matches()
                || text.matches("^(?:新增条件|限定|筛选|只看).+(?:或|且).+(?:为|是|=).+")
                || DATE.matcher(clean(text)).matches()
                || text.matches("^再限定.+(?:等于|为|是|=).+")
                || (text.startsWith("再") && SpokenOrder.direction(text) != null)
                || CHANGE.matcher(text).matches()
                || ROW.matcher(text).matches()
                || text.matches("^(?:只看|排除|去掉|不含|新增条件|再加上?|筛选).+(?:等于|为|是|=).+")
                || text.matches("^再按.+(?:分组|拆分|统计|汇总)$");
    }

    static boolean command(String text) {
        String first = clean(text).split("[，,；;]|并且|同时|并(?=按|只看|排除|改为|改成|去掉|再加)", 2)[0];
        return GROUP.matcher(first).matches()
                || FILTER.matcher(first).matches()
                || first.matches("同比|(?:和|与)?去年同期(?:比|对比|比较)?")
                || PERIODS.containsKey(first.replaceFirst("^(?:改为|改成|换成|那)", ""));
    }

    @Nullable SemanticQuery apply(String text) {
        if (time == null || time.allRecords() || original.detailRows() || text.length() > 180) {
            return null;
        }
        var words = clean(text).split("[，,；;]|并且|同时|并(?=按|只看|排除|改为|改成|去掉|再加)", -1);
        if (words.length > 6) {
            return null;
        }
        for (String word : words) {
            if (!one(word.strip())) {
                return null;
            }
        }
        return new SemanticQuery(
                original.version(),
                original.dataset(),
                List.copyOf(metrics),
                original.derived(),
                List.copyOf(groups),
                clauses.isEmpty()
                        ? null
                        : clauses.size() == 1 ? clauses.getFirst() : FilterNode.and(clauses),
                original.having(),
                time,
                order,
                limit,
                original.options());
    }

    private static String clean(String text) {
        return text.strip().replaceFirst("呢?[?？。]?$", "");
    }

    private boolean one(String word) {
        word = EditLanguage.normalize(word);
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
        if (word.matches("(?:其他|其它|其余|别的|条件|其他条件|其余条件)(?:都)?(?:保持)?不[变动]")) {
            return !touched.isEmpty();
        }
        if (word.startsWith("保留") && word.endsWith("分组")) {
            var kept = dimension(word.substring(2, word.length() - 2));
            return kept != null
                    && !touched.isEmpty()
                    && groups.size() == 1
                    && groups.getFirst().dimension().equals(kept.key());
        }
        var edit = EditLanguage.metric(word);
        if (edit != null) {
            return metric(edit);
        }
        return applyClause(word);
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
        var date = DATE.matcher(word);
        if (date.matches()) {
            word = date.group(1);
        }
        var month = EditLanguage.month(word.replaceFirst("^(?:改为|改成|换成|那)", ""), queries.today());
        if (month != null) {
            if (!touched.add("time")
                    || time.days() != null
                    || time.grain() != null
                    || !time.compare().isEmpty()) {
                return false;
            }
            time =
                    new TimeSpec(
                            time.field(), null, month, List.of(), time.timezone(), time.calendar());
            return true;
        }
        if (SpokenOrder.direction(word) != null || TOP.matcher(word).matches()) {
            return rank(word);
        }
        return clause(word.replaceFirst("^再限定", "限定"));
    }

    private boolean metric(EditLanguage.MetricEdit edit) {
        String term = edit.name();
        if (term != null && EditLanguage.month(term, queries.today()) != null) {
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
        var matches =
                model.metrics().stream()
                        .filter(m -> m.name().equals(value) || m.synonyms().contains(value))
                        .filter(m ->
                                SemanticSearch.queryable(model, m, scope)
                                        && model.datasetsOf(m.key()).equals(List.of(ds.key())))
                        .toList();
        if (matches.isEmpty() && edit.index() < 0) {
            return filter("只看", null, value);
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
            branches.add(FilterNode.leaf(d.key(), "eq", value));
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
                    || !order.isEmpty()
                    || !touched.add("group")) {
                return false;
            }
            groups.clear();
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
        String period = PERIODS.get(word.replaceFirst("^(?:改为|改成|换成|那)", ""));
        if (period != null) {
            if (!touched.add("time")
                    || time.days() != null
                    || time.grain() != null
                    || !time.compare().isEmpty()) {
                return false;
            }
            time =
                    new TimeSpec(
                            time.field(),
                            null,
                            TimeSpec.TimeRange.relative(period, null),
                            List.of(),
                            time.timezone(),
                            time.calendar());
            return true;
        }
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
                var leaves =
                        clauses.stream()
                                .filter(c -> "eq".equals(c.op()) && previous.equals(c.value()))
                                .toList();
                if (leaves.size() != 1) {
                    return false;
                }
                var selected = model.dimension(leaves.getFirst().field()).orElse(null);
                return selected != null && filter("替换", selected.name(), next);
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
            if (order.size() != 1 || !touched.add("limit")) {
                return false;
            }
            limit = top.group(1) == null ? 1 : Integer.parseInt(top.group(1));
            return true;
        }
        if (!touched.add("order") || limit != null) {
            return false;
        }
        var target = SpokenOrder.withoutDirection(word).replaceFirst("^(?:再)?(?:把|将|按)?", "");
        // 只有唯一计算列才能解释“按结果”，不能把分子或分母作为排序依据。
        if (!original.derived().isEmpty()) {
            if (original.derived().size() != 1 || !target.matches("计算结果|结果|比值")) {
                return false;
            }
            var result = original.derived().getFirst();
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

    private static boolean namesMetric(String target, io.staffos.semantic.model.Metric metric) {
        return target.equals(metric.name())
                || metric.synonyms().contains(target)
                || target.equals("金额") && Set.of("元", "CNY", "人民币").contains(metric.unit());
    }

    private boolean group(java.util.regex.Matcher group) {
        if (original.limit() != null || original.having() != null || !touched.add("group")) {
            return false;
        }
        boolean append = "再".equals(group.group(1)) || "增加".equals(group.group(1));
        if (!append && groups.size() > 1) {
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

    private boolean visible(Dimension d) {
        return SemanticSearch.visible(model, d.domain(), scope)
                && ds.fieldForDimension(d.key())
                        .filter(f -> f.sensitivity() <= scope.clearance())
                        .isPresent();
    }

    private @Nullable Dimension dimension(String name) {
        var dims =
                model.dimensions().stream()
                        .filter(d -> d.name().equals(name) || d.synonyms().contains(name))
                        .filter(this::visible)
                        .toList();
        if (dims.isEmpty() && name.length() >= 2) {
            dims =
                    model.dimensions().stream()
                            .filter(d -> d.name().endsWith(name))
                            .filter(this::visible)
                            .toList();
        }
        return dims.size() == 1 ? dims.getFirst() : null;
    }

    /** 删除或替换操作只能作用在唯一的顶层条件，不能拆开原先的或条件。 */
    private boolean touch(String key) {
        var existing =
                clauses.stream()
                        .filter(c -> c.leaves().stream().anyMatch(f -> key.equals(f.field())))
                        .toList();
        return touched.add("dim:" + key)
                && (existing.isEmpty()
                        || existing.size() == 1
                                && existing.getFirst().isLeaf()
                                && Set.of("eq", "in", "ne", "not_in")
                                        .contains(existing.getFirst().op()));
    }

    private @Nullable Dimension resolve(@Nullable String label, List<String> values) {
        var named = label == null ? null : dimension(label);
        if (label != null && named == null) {
            return null;
        }
        var options =
                named == null
                        ? model.dimensions().stream().filter(this::visible).toList()
                        : List.of(named);
        if (options.size() > 12) {
            return null;
        }
        Dimension found = null;
        for (var d : options) {
            var choices = queries.values(d.key(), ds, model, scope, values);
            if (choices.isEmpty() || !choices.get().complete()) {
                return null;
            }
            if (choices.get().values().containsAll(values)) {
                if (found != null) {
                    return null;
                }
                found = d;
            }
        }
        return found;
    }

    private boolean filter(String action, @Nullable String label, String term) {
        var values = List.of(term.split("或者|或|、|和|与", -1));
        if (values.size() > 10
                || values.stream().anyMatch(String::isBlank)
                || values.stream().distinct().count() != values.size()) {
            return false;
        }
        var d = resolve(label, values);
        if (d == null) {
            return false;
        }
        if (touched.contains("dim:" + d.key())) {
            // 用户再次明确剩余集合时只允许核对相等，不能以第二句覆盖冲突的第一句。
            return "只看".equals(action)
                    && clauses.stream()
                            .anyMatch(c ->
                                    d.key().equals(c.field())
                                            && ("eq".equals(c.op())
                                                            && values.equals(List.of(c.value()))
                                                    || "in".equals(c.op())
                                                            && values.equals(c.value())));
        }
        if (!touch(d.key())) {
            return false;
        }
        String key = d.key();
        var old = clauses.stream().filter(c -> key.equals(c.field())).findFirst().orElse(null);
        boolean exclude = Set.of("排除", "去掉", "不含").contains(action);
        List<String> next = new ArrayList<>(values);
        if (old != null) {
            return update(old, action, next, exclude);
        } else if (action.equals("替换")) {
            return false;
        }
        return append(key, next, exclude);
    }

    private boolean update(FilterNode old, String action, List<String> values, boolean exclude) {
        boolean negative = "ne".equals(old.op()) || "not_in".equals(old.op());
        var prior =
                old.value() instanceof List<?> vs
                        ? vs.stream().map(Object::toString).toList()
                        : List.of(String.valueOf(old.value()));
        var next = new ArrayList<>(values);
        if (exclude && !negative) {
            if (!prior.containsAll(values)) {
                return false;
            }
            next = new ArrayList<>(prior);
            next.removeAll(values);
            exclude = false;
        } else if (exclude || action.startsWith("再加")) {
            if (!exclude && negative) {
                return false;
            }
            next = new ArrayList<>(prior);
            for (String value : values) {
                if (!next.contains(value)) {
                    next.add(value);
                }
            }
        } else if (!Set.of("替换", "只看", "只保留", "改为", "改成").contains(action)) {
            return false;
        }
        clauses.remove(old);
        return append(old.field(), next, exclude);
    }

    private boolean append(String key, List<String> next, boolean exclude) {
        if (next.isEmpty()) {
            return false;
        }
        clauses.add(
                next.size() == 1
                        ? FilterNode.leaf(key, exclude ? "ne" : "eq", next.getFirst())
                        : FilterNode.leaf(key, exclude ? "not_in" : "in", List.copyOf(next)));
        return true;
    }
}
