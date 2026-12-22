package io.staffos.agent;

import io.staffos.agent.nlq.ParseOutcome;
import io.staffos.agent.nlq.RuleBasedQuestionParser;
import io.staffos.agent.nlq.Turn;
import io.staffos.common.Scope;
import io.staffos.semantic.model.SemanticModel;
import java.util.List;
import org.jspecify.annotations.Nullable;

/** What a question limited to chosen datasets may use, and what it asks for beyond them. */
final class DatasetLimits {
  private DatasetLimits() {}

  /** The model with only the metrics computed on the given datasets (all when none are given). */
  static SemanticModel limitTo(SemanticModel model, List<String> datasets) {
    if (datasets.isEmpty()) {
      return model;
    }
    SemanticModel.Builder b = model.toBuilder();
    for (var m : model.metrics()) {
      if (!datasets.containsAll(model.datasetsOf(m.key()))) {
        b.removeMetric(m.key());
      }
    }
    // 限定数据的维度目录也只包含这些数据集实际绑定的字段，避免模型看到其他文件的同名列。
    var allowed = new java.util.HashSet<String>();
    for (String key : datasets) {
      model
          .dataset(key)
          .ifPresent(ds ->
              ds.fields()
                  .forEach(f -> {
                    if (f.dimension() != null) {
                      allowed.add(f.dimension());
                    }
                  }));
    }
    for (var dim : model.dimensions()) {
      if (!allowed.contains(dim.key())) {
        b.removeDimension(dim.key());
      }
    }
    return b.build();
  }

  // 全目录仅用于本地范围检查，避免把限定外的元数据发送给模型。
  static ParseOutcome.@Nullable Understood locally(
      String message, SemanticModel model, Scope scope, Turn turn) {
    return new RuleBasedQuestionParser().parse(message, model, scope, turn)
            instanceof ParseOutcome.Understood u
        ? u
        : null;
  }

  static List<String> outsideMetrics(
      ParseOutcome.Understood u, SemanticModel model, List<String> datasets) {
    return u.query().metrics().stream()
        .map(m -> m.metric())
        .filter(k -> !datasets.containsAll(model.datasetsOf(k)))
        .map(k -> model.metric(k).map(x -> x.name()).orElse(k))
        .toList();
  }

  /** A split or filter none of the chosen datasets has. */
  static @Nullable String unboundDimension(
      ParseOutcome.Understood u, SemanticModel model, List<String> datasets) {
    var dimensions = new java.util.LinkedHashSet<>(u.frame().dimensions());
    dimensions.addAll(u.frame().filters().keySet());
    return dimensions.stream()
        .filter(dim ->
            datasets.stream()
                .noneMatch(
                    k -> model.dataset(k).flatMap(ds -> ds.fieldForDimension(dim)).isPresent()))
        .findFirst()
        .orElse(null);
  }
}
