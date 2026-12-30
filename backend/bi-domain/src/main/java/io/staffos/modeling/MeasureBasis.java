package io.staffos.modeling;

import io.staffos.common.Scope;
import io.staffos.semantic.model.Dataset;
import io.staffos.semantic.model.Enums.Additivity;
import io.staffos.semantic.model.Enums.AggFunction;
import io.staffos.semantic.model.Enums.CaliberStatus;
import io.staffos.semantic.model.SemanticModel;
import io.staffos.semantic.service.SemanticSearch;
import java.util.LinkedHashMap;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/** 逐字段收集同一发布数据集上当前可见的原子度量，计数单位不能充当原字段单位。 */
public record MeasureBasis(@Nullable String unit, boolean summable) {
    public static Map<String, MeasureBasis> published(
            SemanticModel model, Scope scope, Dataset dataset) {
        Map<String, MeasureBasis> units = new LinkedHashMap<>();
        for (var metric : model.metrics()) {
            if (metric.defaultCaliber() == null
                    || !SemanticSearch.queryable(model, metric, scope)) {
                continue;
            }
            var caliber = model.caliber(metric.defaultCaliber()).orElseThrow();
            var agg = caliber.aggregation();
            if (caliber.status() != CaliberStatus.ACTIVE
                    || !dataset.key().equals(caliber.dataset())
                    || agg == null
                    || agg.fn() == AggFunction.COUNT
                    || agg.fn() == AggFunction.COUNT_DISTINCT
                    || metric.unit() == null
                    || metric.unit().isBlank()) {
                continue;
            }
            boolean sum =
                    agg.fn() == AggFunction.SUM
                            && caliber.additivity() == Additivity.ADDITIVE
                            && java.util.Objects.equals(dataset.timeField(), caliber.timeField());
            units.merge(agg.field(), new MeasureBasis(metric.unit(), sum), MeasureBasis::merge);
        }
        return Map.copyOf(units);
    }

    private MeasureBasis merge(MeasureBasis other) {
        if (unit == null || other.unit == null || !UnitEvidence.same(unit, other.unit)) {
            return new MeasureBasis(null, false);
        }
        return new MeasureBasis(unit, summable || other.summable);
    }

    public String explain() {
        if (unit == null) {
            return "已发布单位冲突，请先核实";
        }
        var value = UnitEvidence.of(unit);
        return "已发布单位 " + (value == null ? unit : value.explain());
    }

    public boolean accepts(String requested) {
        return unit != null && UnitEvidence.same(unit, requested);
    }
}
