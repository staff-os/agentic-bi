package io.staffos.app.config;

import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.common.Scope;
import io.staffos.evolution.CaliberProposals;
import io.staffos.metrics.CaliberChange;
import io.staffos.metrics.Definition;
import io.staffos.metrics.MetricChangeStore;
import io.staffos.metrics.MetricService;
import io.staffos.semantic.model.FieldFilter;
import io.staffos.semantic.model.MetricCaliber;
import io.staffos.semantic.model.SemanticModel;
import io.staffos.semantic.service.SemanticRepository;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/** Turns caliber changes proposed in conversations into ordinary drafts of metric management. */
final class MetricCaliberProposals implements CaliberProposals {
  private final SemanticRepository semantics;
  private final MetricService metrics;
  private final MetricChangeStore changes;

  MetricCaliberProposals(
      SemanticRepository semantics, MetricService metrics, MetricChangeStore changes) {
    this.semantics = semantics;
    this.metrics = metrics;
    this.changes = changes;
  }

  @Override
  public boolean includes(Condition c) {
    MetricCaliber current = current(c.metric()).orElse(null);
    return current != null
        && filter(c, current).filter(f -> current.filters().contains(f)).isPresent();
  }

  @Override
  public String draft(Scope steward, Condition c, String reason) {
    MetricCaliber current =
        current(c.metric())
            .orElseThrow(() -> new BiException(ErrorCode.CONFLICT, "指标没有生效的口径，请在指标目录中处理"));
    FieldFilter added =
        filter(c, current)
            .orElseThrow(
                () -> new BiException(ErrorCode.CONFLICT, "这个指标的数据集没有所需维度，不能直接加条件，请在指标目录中处理"));
    Definition now = Definition.of(current);
    List<FieldFilter> filters = new ArrayList<>(now.filters());
    if (!filters.contains(added)) {
      filters.add(added);
    }
    Definition next =
        new Definition(
            now.aggregation(),
            now.numerator(),
            now.denominator(),
            filters,
            now.timeField(),
            now.additivity(),
            now.expression());
    return metrics.create(steward, c.metric(), next, "对话沉淀：" + reason).caliberId();
  }

  @Override
  public void discard(Scope steward, String caliber) {
    CaliberChange c = changes.change(caliber).orElse(null);
    if (c != null) {
      metrics.delete(steward, c.metric(), c.version());
    }
  }

  @Override
  public Progress progress(String caliber) {
    CaliberChange c = changes.change(caliber).orElse(null);
    if (c == null) {
      return Progress.DROPPED;
    }
    return c.open() ? Progress.OPEN : Progress.ADOPTED;
  }

  private Optional<MetricCaliber> current(String metric) {
    SemanticModel model = semantics.current();
    return model.metric(metric).flatMap(m -> model.caliber(String.valueOf(m.defaultCaliber())));
  }

  /** The condition on the field the caliber's dataset binds to the dimension. */
  private Optional<FieldFilter> filter(Condition c, MetricCaliber caliber) {
    return semantics
        .current()
        .dataset(caliber.dataset())
        .flatMap(ds -> ds.fieldForDimension(c.dimension()))
        .map(f -> new FieldFilter(f.key(), c.op(), List.of(c.value())));
  }
}
