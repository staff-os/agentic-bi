package io.staffos.app.intelligence;

import io.micrometer.core.instrument.MeterRegistry;
import io.staffos.agent.nlq.QuestionCheck;
import io.staffos.agent.nlq.QuestionCheck.Aspect;
import io.staffos.agent.nlq.QuestionCheck.Mode;
import io.staffos.agent.nlq.QuestionCheck.Status;
import io.staffos.app.intelligence.BusinessQuery.Plan;
import io.staffos.app.intelligence.BusinessQuery.Selection;
import io.staffos.query.protocol.SemanticQuery.DimensionRef;
import io.staffos.query.protocol.SemanticQuery.MetricRef;
import io.staffos.query.protocol.TimeSpec.TimeRange;
import io.staffos.semantic.model.Dataset;
import io.staffos.semantic.model.SemanticModel;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.springframework.stereotype.Component;

/** 对话卡片已确认的要求来自原句和用户补充。执行前独立核对重建的计划，不访问业务库。 */
@Component
final class BusinessPlanCheck {
    private final Mode mode;
    private final MeterRegistry meters;

    BusinessPlanCheck(QuestionCheck checks, MeterRegistry meters) {
        this.mode = checks.mode();
        this.meters = meters;
    }

    void verify(SemanticModel model, Selection confirmed, Plan actual) {
        if (mode == Mode.OFF) {
            return;
        }
        Map<Aspect, Status> items;
        try {
            items = inspect(model, confirmed, actual);
        } catch (RuntimeException unavailable) {
            record("CHECK", "UNAVAILABLE");
            if (mode == Mode.ACTIVE) {
                throw OntologyPaths.changed();
            }
            return;
        }
        items.forEach((aspect, status) -> record(aspect.name(), status.name()));
        if (mode == Mode.ACTIVE && items.containsValue(Status.CONFLICT)) {
            throw OntologyPaths.changed();
        }
    }

    private void record(String aspect, String status) {
        try {
            meters.counter(
                            "bi.question.business.requirement",
                            "mode",
                            mode.name(),
                            "aspect",
                            aspect,
                            "status",
                            status)
                    .increment();
        } catch (RuntimeException ignored) {
            // 监控不可用不能改变本轮判定。
        }
    }

    static Map<Aspect, Status> inspect(SemanticModel model, Selection confirmed, Plan plan) {
        var checks = new EnumMap<Aspect, Status>(Aspect.class);
        var q = plan.query();
        var time = q.time();
        checks.put(
                Aspect.PERIOD,
                status(
                        time != null
                                && TimeRange.absolute(confirmed.start(), confirmed.end())
                                        .equals(time.range())
                                && Objects.equals(confirmed.grain(), time.grain())
                                && time.compare().isEmpty()));
        var expected =
                confirmed.measures().stream()
                        .map(m ->
                                new MetricRef(
                                        m.metric(),
                                        model.metric(m.metric()).orElseThrow().defaultCaliber(),
                                        null))
                        .toList();
        checks.put(Aspect.METRIC, status(expected.equals(q.metrics())));
        var group = confirmed.groupKey();
        checks.put(
                Aspect.GROUP,
                status(
                        group == null
                                ? q.dimensions().isEmpty()
                                : List.of(DimensionRef.of(group)).equals(q.dimensions())));
        checks.put(Aspect.TIME_ROLE, role(model, confirmed, plan));
        return checks;
    }

    private static Status status(boolean matches) {
        return matches ? Status.MATCHED : Status.CONFLICT;
    }

    /** 统计区间与历史观察日来自两条独立证据，日期一致也不能互相替代。 */
    private static Status role(SemanticModel model, Selection confirmed, Plan plan) {
        if (confirmed.links().isEmpty()) {
            return confirmed.asOf() == null ? Status.UNCOVERED : Status.CONFLICT;
        }
        for (var ref : confirmed.links()) {
            var relation = model.ontologyAsset(ref.id()).orElseThrow();
            var link = Objects.requireNonNull(relation.relation());
            var source = model.ontologyAsset(link.source().id()).orElseThrow();
            var fact = plan.view().dataset(source.dataset()).orElseThrow();
            var matches =
                    fact.joins().stream()
                            .map(Dataset.Join::binding)
                            .filter(Objects::nonNull)
                            .filter(b -> b.id().equals(ref.id()) && b.revision() == ref.revision())
                            .toList();
            if (matches.size() != 1 || !plan.references().contains(ref)) {
                return Status.CONFLICT;
            }
            var window = matches.getFirst().window();
            var binding = link.timeBinding();
            boolean valid =
                    switch (binding.mode()) {
                        case AS_OF ->
                                window != null
                                        && confirmed.asOf() != null
                                        && window.day() == "DATE".equals(binding.precision())
                                        && (window.day()
                                                        ? LocalDate.parse(confirmed.asOf())
                                                                .atStartOfDay()
                                                        : LocalDateTime.parse(confirmed.asOf()))
                                                .equals(window.observation());
                        case AT_EVENT ->
                                window != null
                                        && confirmed.asOf() == null
                                        && window.factColumn() != null
                                        && fact.field(Objects.requireNonNull(binding.factTime()))
                                                .filter(field ->
                                                        field.expr()
                                                                .equals(
                                                                        fact.baseAlias()
                                                                                + "."
                                                                                + window
                                                                                        .factColumn()))
                                                .isPresent();
                        default -> window == null && confirmed.asOf() == null;
                    };
            if (!valid) {
                return Status.CONFLICT;
            }
        }
        return Status.MATCHED;
    }
}
