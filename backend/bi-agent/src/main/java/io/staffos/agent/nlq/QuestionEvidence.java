package io.staffos.agent.nlq;

import io.staffos.agent.nlq.QuestionCheck.Aspect;
import io.staffos.agent.nlq.QuestionCheck.Items;
import io.staffos.agent.nlq.QuestionCheck.Result;
import io.staffos.common.Scope;
import io.staffos.query.protocol.FilterNode;
import io.staffos.query.protocol.SemanticQuery;
import io.staffos.query.protocol.TimeSpec;
import io.staffos.query.time.Today;
import io.staffos.semantic.model.Enums.AggFunction;
import io.staffos.semantic.model.SemanticModel;
import io.staffos.semantic.service.CaliberResolver;
import java.util.List;
import java.util.Objects;
import org.jspecify.annotations.Nullable;

/** 独立读取首问。提取入口刻意不接收候选计划，不以候选字段缩小原文歧义，也不回查业务成员。 */
record QuestionEvidence(
        String metric,
        List<String> groups,
        TimeSpec time,
        LanguageRequest.@Nullable Rank rank,
        @Nullable FilterNode members,
        List<Extra.RowLimit> rows,
        List<Threshold> totals,
        List<ConditionalLimits.Quantity> quantities) {

    static @Nullable QuestionEvidence read(
            String text, SemanticModel model, Scope scope, Today clock) {
        try {
            var input = LanguageInput.read(text);
            if (!input.literals().isEmpty()) {
                return null;
            }
            if (ConditionalLimits.ORDERED.matcher(input.text()).find()) {
                return numeric(input.text(), model, scope, clock);
            }
            var direction = SpokenOrder.direction(text);
            var plain = SpokenOrder.withoutDirection(text);
            var ranking = Ranking.of(plain);
            LanguageRequest.Rank rank = null;
            var top = ranking.top();
            if (top != null && direction == null) {
                if (Ranking.in(plain.substring(ranking.at() + 1))) {
                    return null;
                }
                rank = new LanguageRequest.Rank(top, ranking.ascending());
                plain = Ranking.unranked(plain).strip();
            } else if (direction != null && ranking.at() < 0) {
                rank = new LanguageRequest.Rank(0, direction);
            }
            var request =
                    RuleEvidence.read(plain, model, scope, List.of(), Day.plain(clock.today()));
            var bound = BoundRequest.bind(request);
            if (bound.isEmpty() || !request.select(ParsedRequest.Ratio.class).isEmpty()) {
                return null;
            }
            var expected = bound.get().reference();
            return new QuestionEvidence(
                    expected.metrics().getFirst().metric(),
                    expected.dimensions().stream()
                            .map(SemanticQuery.DimensionRef::dimension)
                            .toList(),
                    Objects.requireNonNull(expected.time()),
                    rank,
                    expected.filters(),
                    List.of(),
                    List.of(),
                    List.of());
        } catch (IllegalArgumentException | java.time.DateTimeException invalid) {
            // 不完整的引号、无法表达的日期等不能被记为已核对。
            return null;
        }
    }

    /** 把每条数字要求归到记录或分组，单位按当前发布口径换算。存在未解释的片段就放弃该组证据。 */
    private static @Nullable QuestionEvidence numeric(
            String text, SemanticModel model, Scope scope, Today clock) {
        var catalog = new LanguageCatalog(model, scope, false);
        var window = LanguageWindow.read(text, clock.today(), catalog);
        if (window == null || window.range() == null || window.comparison() != null) {
            return null;
        }
        var parts = ConditionalText.split(window.remaining());
        var output = ConditionalText.output(parts, catalog);
        if (output == null) {
            return null;
        }
        var limits = new ConditionalLimits(catalog, output);
        var members = new ConditionalMembers(output.source(), catalog);
        for (var part : parts) {
            if (part == output.part()) {
                continue;
            }
            if (ConditionalLimits.numeric(part.text())) {
                if (!limits.add(part)) {
                    return null;
                }
            } else if (!members.add(part)) {
                return null;
            }
        }
        if (limits.rows().isEmpty() && limits.totals().isEmpty()) {
            return null;
        }
        var time = new TimeSpec(null, window.grain(), window.range(), List.of(), null, null);
        return new QuestionEvidence(
                output.metric(),
                output.request().groups(),
                time,
                output.request().rank(),
                null,
                limits.rows(),
                limits.totals(),
                limits.quantities());
    }

    void compare(
            Today clock, SemanticModel model, Scope scope, SemanticQuery candidate, Items items) {
        var actual = candidate.time();
        items.check(
                Aspect.PERIOD,
                actual != null
                        && actual.range() != null
                        && (Objects.equals(time.range(), actual.range())
                                || clock.period(time.range()).equals(clock.period(actual.range())))
                        && sameGrouping(actual)
                        && time.compare().equals(actual.compare()),
                Result.PERIOD);
        if (!groups.isEmpty()) {
            var selected =
                    candidate.dimensions().stream()
                            .map(d -> Objects.requireNonNullElse(d.level(), d.dimension()))
                            .toList();
            if (selected.stream().allMatch(d -> model.dimension(d).isPresent())) {
                items.check(
                        Aspect.GROUP,
                        groups.size() == selected.size()
                                && java.util.Set.copyOf(groups)
                                        .equals(java.util.Set.copyOf(selected)),
                        Result.GROUP);
            }
        }
        if (members != null) {
            items.check(
                    Aspect.MEMBER,
                    QuestionCheck.requires(members, candidate.filters()),
                    Result.MEMBER);
        }
        if (rank != null) {
            var order = candidate.orderBy();
            items.check(
                    Aspect.ORDER,
                    !order.isEmpty()
                            && order.getFirst().desc() != rank.ascending()
                            && metric.equals(order.getFirst().field())
                            && Objects.equals(
                                    rank.count() == 0 ? null : Integer.valueOf(rank.count()),
                                    candidate.limit()),
                    Result.ORDER);
        }
        numeric(candidate, items);
        metric(model, scope, candidate, items);
    }

    /** 日期已独立核实。只允许隐式整周或整月在同一自然周期内增加一个常量分组。 */
    private boolean sameGrouping(TimeSpec actual) {
        if (Objects.equals(time.grain(), actual.grain())) {
            return true;
        }
        var range = actual.range();
        if (time.grain() != null
                || range == null
                || !time.compare().isEmpty()
                || !Integer.valueOf(1).equals(range.n())) {
            return false;
        }
        return ("week".equals(actual.grain()) && "last_n_weeks".equals(range.relative()))
                || ("month".equals(actual.grain()) && "last_n_months".equals(range.relative()));
    }

    private void numeric(SemanticQuery candidate, Items items) {
        if (!rows.isEmpty()) {
            items.check(
                    Aspect.ROW,
                    rows.stream()
                            .allMatch(r -> QuestionCheck.requires(r.node(), candidate.filters())),
                    Result.ROW);
        }
        if (!totals.isEmpty()) {
            items.check(
                    Aspect.HAVING,
                    totals.stream()
                            .allMatch(
                                    t -> QuestionCheck.requires(t.node(null), candidate.having())),
                    Result.HAVING);
        }
        // 丢失字段或错层不能推断为单位换算错误。只有同层同列的唯一比较项才能说明换算是否一致。
        boolean complete = !quantities.isEmpty();
        for (var quantity : quantities) {
            var tree = quantity.row() ? candidate.filters() : candidate.having();
            var bound = quantity.bound();
            if (tree == null) {
                complete = false;
                continue;
            }
            var hits =
                    tree.leaves().stream()
                            .filter(f ->
                                    Objects.equals(f.field(), bound.field())
                                            && Objects.equals(f.op(), bound.op())
                                            && f.value() instanceof Number)
                            .toList();
            if (hits.size() != 1) {
                complete = false;
            } else if (!QuestionCheck.requires(bound, hits.getFirst())) {
                items.check(Aspect.UNIT, false, quantity.row() ? Result.ROW : Result.HAVING);
                return;
            }
        }
        if (complete) {
            items.check(Aspect.UNIT, true, Result.ROW);
        }
    }

    /** 显式口径与个人口径可能不同。对照其实际日期列、计数方法和来源，不能只看指标名。 */
    private void metric(SemanticModel model, Scope scope, SemanticQuery candidate, Items items) {
        if (candidate.metrics().stream().anyMatch(m -> model.metric(m.metric()).isEmpty())) {
            return;
        }
        boolean same =
                candidate.metrics().size() == 1
                        && metric.equals(candidate.metrics().getFirst().metric())
                        && candidate.metrics().getFirst().projection() == null;
        var resolver = new CaliberResolver();
        var expected = resolver.resolve(model, metric, null, scope.userId()).caliber();
        var agg = expected.aggregation();
        boolean counting =
                agg != null
                        && (agg.fn() == AggFunction.COUNT
                                || agg.fn() == AggFunction.COUNT_DISTINCT);
        items.check(Aspect.METRIC, same, Result.METRIC);
        if (!same) {
            if (counting) {
                items.check(Aspect.IDENTITY, false, Result.IDENTITY);
            }
            return;
        }
        var ref = candidate.metrics().getFirst();
        var actual = resolver.resolve(model, metric, ref.caliber(), scope.userId()).caliber();
        var time = candidate.time();
        var field = time == null ? null : time.field();
        items.check(
                Aspect.TIME_ROLE,
                expected.timeField().equals(field == null ? actual.timeField() : field),
                Result.TIME_ROLE);
        if (counting) {
            items.check(
                    Aspect.IDENTITY,
                    expected.dataset().equals(actual.dataset())
                            && Objects.equals(agg, actual.aggregation()),
                    Result.IDENTITY);
        }
    }
}
