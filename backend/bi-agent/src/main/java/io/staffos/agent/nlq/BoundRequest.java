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

/** 离线对照使用的唯一解释，不代表通过了权限、成员或执行校验。 */
public final class BoundRequest {
    private final ParsedRequest request;

    private BoundRequest(ParsedRequest request) {
        this.request = request;
    }

    public static Optional<BoundRequest> bind(ParsedRequest request) {
        var filters = request.select(Condition.class);
        if (!request.problems().isEmpty()
                || request.sourceScope().datasets().size() > 1
                || request.select(Measure.class).size() != 1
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
        var conditions =
                request.select(Condition.class).stream()
                        .map(c -> FilterNode.leaf(c.dimension(), "eq", c.value()))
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
                List.of(MetricRef.of(request.select(Measure.class).getFirst().key())),
                List.of(),
                request.select(Group.class).stream()
                        .map(g -> DimensionRef.of(g.dimension()))
                        .toList(),
                filters,
                null,
                new TimeSpec(
                        null,
                        null,
                        request.select(Period.class).getFirst().range(),
                        List.of(),
                        null,
                        null),
                List.of(),
                null,
                null);
    }
}
