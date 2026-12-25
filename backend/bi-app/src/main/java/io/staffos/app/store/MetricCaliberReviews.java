package io.staffos.app.store;

import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.common.Scope;
import io.staffos.evolution.CaliberReviews;
import io.staffos.metrics.CaliberChange;
import io.staffos.metrics.Definition;
import io.staffos.metrics.MetricChangeStore;
import io.staffos.metrics.MetricService;
import io.staffos.semantic.model.Enums.CaliberStatus;
import io.staffos.semantic.model.FieldFilter;
import io.staffos.semantic.model.Metric;
import io.staffos.semantic.model.MetricCaliber;
import io.staffos.semantic.model.SemanticModel;
import io.staffos.semantic.service.SemanticRepository;
import java.util.List;
import org.springframework.stereotype.Component;

/** 对话沉淀的口径修改走指标管理的评审，与手工修改遵守同样的双人规则。 */
@Component
public class MetricCaliberReviews implements CaliberReviews {
    private final SemanticRepository semantics;
    private final MetricService metrics;
    private final MetricGovernance governance;
    private final MetricChangeStore changes;

    public MetricCaliberReviews(
            SemanticRepository semantics,
            MetricService metrics,
            MetricGovernance governance,
            MetricChangeStore changes) {
        this.semantics = semantics;
        this.metrics = metrics;
        this.governance = governance;
        this.changes = changes;
    }

    @Override
    public String submit(Scope steward, String metric, List<FieldFilter> filters, String reason) {
        SemanticModel model = semantics.current(steward);
        Definition now =
                model.metric(metric)
                        .map(Metric::defaultCaliber)
                        .flatMap(model::caliber)
                        .map(Definition::of)
                        .orElseThrow(() ->
                                new BiException(ErrorCode.NOT_FOUND, "指标 " + metric + " 没有当前口径"));
        Definition next =
                new Definition(
                        now.aggregation(),
                        now.numerator(),
                        now.denominator(),
                        filters,
                        now.timeField(),
                        now.additivity(),
                        now.expression());
        CaliberChange draft = metrics.create(steward, metric, next, reason);
        return metrics.submit(steward, metric, draft.version(), null).caliberId();
    }

    @Override
    public State state(String caliber) {
        return changes.change(caliber)
                .map(c ->
                        switch (c.status()) {
                            case DRAFT -> State.DRAFT;
                            case REVIEW -> State.REVIEW;
                            case ACTIVE, RETIRED -> State.APPROVED;
                        })
                .orElse(State.GONE);
    }

    @Override
    public boolean computes(String caliber, MetricCaliber proposed) {
        return changes.change(caliber)
                .map(c ->
                        c.definition()
                                .toCaliber(
                                        c.metric(),
                                        c.version(),
                                        c.dataset(),
                                        c.reason(),
                                        CaliberStatus.REVIEW,
                                        null)
                                .contentSignature()
                                .equals(proposed.contentSignature()))
                .orElse(false);
    }

    @Override
    public void approve(Scope steward, String metric, String caliber) {
        int version =
                changes.change(caliber)
                        .map(CaliberChange::version)
                        .orElseThrow(() -> new BiException(ErrorCode.NOT_FOUND, "评审版本不存在"));
        governance.decide(steward, metric, version, true, null);
    }

    @Override
    public void rollback(Scope steward, String metric, String reason) {
        metrics.rollback(steward, metric, reason);
    }
}
