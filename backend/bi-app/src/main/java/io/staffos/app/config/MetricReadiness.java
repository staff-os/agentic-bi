package io.staffos.app.config;

import io.staffos.freshness.FreshnessService;
import io.staffos.monitor.DataReadiness;
import io.staffos.semantic.model.SemanticModel;
import io.staffos.semantic.service.SemanticRepository;
import java.time.LocalDate;
import java.util.LinkedHashSet;
import java.util.List;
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
        SemanticModel model = semantics.forTenant(tenant);
        Set<String> datasets = new LinkedHashSet<>();
        for (String key : metrics) {
            datasets.addAll(model.datasetsOf(key));
        }
        FreshnessService.Readiness r = freshness.ready(List.copyOf(datasets), through);
        return new Check(r.ready(), r.reason(), r.latest());
    }
}
