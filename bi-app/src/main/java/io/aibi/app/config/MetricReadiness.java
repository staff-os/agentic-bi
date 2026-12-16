package io.aibi.app.config;

import io.aibi.freshness.FreshnessService;
import io.aibi.monitor.DataReadiness;
import io.aibi.semantic.model.Metric;
import io.aibi.semantic.model.MetricCaliber;
import io.aibi.semantic.model.SemanticModel;
import io.aibi.semantic.service.SemanticRepository;
import java.time.LocalDate;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/** Readiness of metrics: the freshness of the datasets their default calibers read. */
final class MetricReadiness implements DataReadiness {
  private final FreshnessService freshness;
  private final SemanticRepository semantics;

  MetricReadiness(FreshnessService freshness, SemanticRepository semantics) {
    this.freshness = freshness;
    this.semantics = semantics;
  }

  @Override
  public Check check(String tenant, List<String> metrics, @Nullable LocalDate through) {
    SemanticModel model = semantics.current();
    Set<String> datasets = new LinkedHashSet<>();
    for (String key : metrics) {
      Optional<Metric> m = model.metric(key);
      String caliber = m.map(Metric::defaultCaliber).orElse(null);
      Optional<MetricCaliber> c = caliber == null ? Optional.empty() : model.caliber(caliber);
      if (c.isPresent()) {
        datasets.add(c.get().dataset());
      } else {
        model.calibersOf(key).forEach(x -> datasets.add(x.dataset()));
      }
    }
    FreshnessService.Readiness r = freshness.ready(List.copyOf(datasets), through);
    return new Check(r.ready(), r.reason(), r.latest());
  }
}
