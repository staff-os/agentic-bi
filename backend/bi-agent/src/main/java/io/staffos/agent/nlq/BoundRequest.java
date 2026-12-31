package io.staffos.agent.nlq;

import io.staffos.agent.nlq.ParsedRequest.Condition;
import io.staffos.agent.nlq.ParsedRequest.Group;
import io.staffos.agent.nlq.ParsedRequest.Measure;
import io.staffos.agent.nlq.ParsedRequest.Period;
import io.staffos.query.protocol.FilterNode;
import io.staffos.query.protocol.SemanticQuery;
import io.staffos.query.protocol.SemanticQuery.DimensionRef;
import io.staffos.query.protocol.SemanticQuery.MetricRef;
import io.staffos.query.protocol.TimeSpec;
import java.util.List;
import java.util.Optional;

/** 供离线对照和在线原句核对使用的唯一解释，不代表通过了权限、成员或执行校验。 */
public final class BoundRequest {
    private final ParsedRequest request;

    private BoundRequest(ParsedRequest request) {
        this.request = request;
    }

    public static Optional<BoundRequest> bind(ParsedRequest request) {
        var filters = request.select(Condition.class);
        var ratios = request.select(ParsedRequest.Ratio.class);
        var measures = request.select(Measure.class);
        var exclusions = request.select(ParsedRequest.Exclusion.class);
        if (!request.problems().isEmpty()
                || request.sourceScope().datasets().size() > 1
                || ratios.size() > 1
                || measures.size() != 1 + ratios.size()
                || ratios.stream()
                        .anyMatch(r ->
                                !measures.contains(r.numerator())
                                        || !measures.contains(r.denominator())
                                        || r.numerator().key().equals(r.denominator().key()))
                || exclusions.size() > 1
                || exclusions.stream().anyMatch(x -> !filters.contains(x.target()))
                || request.select(ParsedRequest.Comparison.class).size() > 1
                || request.select(ParsedRequest.Grain.class).size() > 1
                || request.select(Period.class).size() != 1
                || request.select(Group.class).size() > 1
                || filters.stream().map(Condition::dimension).distinct().count()
                        != filters.size()) {
            return Optional.empty();
        }
        return Optional.of(new BoundRequest(request));
    }

    public ParsedRequest evidence() {
        return request;
    }

    /** 由独立原句证据建立对照，调用方只能比较，不接入执行路径。 */
    public SemanticQuery reference() {
        var datasets = request.sourceScope().datasets();
        var excluded =
                request.select(ParsedRequest.Exclusion.class).stream()
                        .map(ParsedRequest.Exclusion::target)
                        .toList();
        var ratios = request.select(ParsedRequest.Ratio.class);
        var measures =
                ratios.isEmpty()
                        ? request.select(Measure.class)
                        : List.of(ratios.getFirst().numerator(), ratios.getFirst().denominator());
        var derived =
                ratios.stream()
                        .map(r ->
                                new SemanticQuery.Derived(
                                        "metric_ratio",
                                        "ratio("
                                                + r.numerator().key()
                                                + ", "
                                                + r.denominator().key()
                                                + ")"))
                        .toList();
        var grains = request.select(ParsedRequest.Grain.class);
        var conditions =
                request.select(Condition.class).stream()
                        .map(c ->
                                FilterNode.leaf(
                                        c.dimension(),
                                        excluded.contains(c) ? "ne" : "eq",
                                        c.value()))
                        .toList();
        var filters =
                switch (conditions.size()) {
                    case 0 -> null;
                    case 1 -> conditions.getFirst();
                    default -> FilterNode.and(conditions);
                };
        return new SemanticQuery(
                SemanticQuery.VERSION,
                datasets.isEmpty() ? null : datasets.getFirst(),
                measures.stream().map(m -> MetricRef.of(m.key())).toList(),
                derived,
                request.select(Group.class).stream()
                        .map(g -> DimensionRef.of(g.dimension()))
                        .toList(),
                filters,
                null,
                new TimeSpec(
                        null,
                        grains.isEmpty() ? null : grains.getFirst().unit(),
                        request.select(Period.class).getFirst().range(),
                        request.select(ParsedRequest.Comparison.class).stream()
                                .map(ParsedRequest.Comparison::shift)
                                .toList(),
                        null,
                        null),
                !ratios.isEmpty() && !request.select(Group.class).isEmpty() && grains.isEmpty()
                        ? List.of(new SemanticQuery.OrderBy("metric_ratio", true))
                        : List.of(),
                null,
                null);
    }
}
