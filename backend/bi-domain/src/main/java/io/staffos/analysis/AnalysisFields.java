package io.staffos.analysis;

import io.staffos.common.Scope;
import io.staffos.semantic.model.Dataset;
import io.staffos.semantic.model.Dimension;
import io.staffos.semantic.model.Enums.Additivity;
import io.staffos.semantic.model.Enums.MetricType;
import io.staffos.semantic.model.Metric;
import io.staffos.semantic.model.MetricCaliber;
import io.staffos.semantic.model.SemanticModel;
import io.staffos.semantic.service.SemanticSearch;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.jspecify.annotations.Nullable;

/** The field panel: metrics, dimensions and datasets a user may analyze, and how they fit. */
public final class AnalysisFields {

    private AnalysisFields() {}

    /**
     * Everything the workbench offers.
     *
     * @param datasets datasets, to narrow the panel
     * @param metrics metrics with a live caliber
     * @param dimensions dimensions
     * @param grains time grains
     */
    public record FieldPanel(
            List<PanelDataset> datasets,
            List<PanelMetric> metrics,
            List<PanelDimension> dimensions,
            List<String> grains) {}

    /**
     * A dataset.
     *
     * @param key dataset key
     * @param name display name
     * @param domain subject domain
     */
    public record PanelDataset(String key, String name, String domain) {}

    /**
     * A metric.
     *
     * @param key metric key
     * @param name display name
     * @param domain subject domain key
     * @param domainName subject domain name
     * @param type atomic or composite
     * @param unit unit
     * @param format number, currency or percent
     * @param additive whether its values add up across rows (shares and stacking make sense)
     * @param description what it means
     * @param datasets datasets it is computed on
     */
    public record PanelMetric(
            String key,
            String name,
            String domain,
            String domainName,
            String type,
            String unit,
            String format,
            boolean additive,
            String description,
            List<String> datasets) {}

    /**
     * A dimension.
     *
     * @param key dimension key
     * @param name display name
     * @param domain subject domain
     * @param parent the level above, or null
     * @param child the level below to drill to, or null
     * @param datasets datasets that have it
     */
    public record PanelDimension(
            String key,
            String name,
            String domain,
            @Nullable String parent,
            @Nullable String child,
            List<String> datasets) {}

    /** The field panel for a user. */
    public static FieldPanel of(SemanticModel m, Scope scope) {
        List<PanelDataset> datasets =
                m.datasets().stream()
                        .filter(d -> SemanticSearch.visible(m, d.domain(), scope))
                        .map(d -> new PanelDataset(d.key(), d.name(), d.domain()))
                        .toList();
        List<PanelMetric> metrics = new ArrayList<>();
        for (Metric x : m.metrics()) {
            Optional<MetricCaliber> c = live(m, x);
            if (c.isEmpty() || !SemanticSearch.queryable(m, x, scope)) {
                continue;
            }
            boolean composite = x.type() == MetricType.COMPOSITE || c.get().isComposite();
            metrics.add(
                    new PanelMetric(
                            x.key(),
                            x.name(),
                            x.domain(),
                            m.domain(x.domain()).map(d -> d.name()).orElse(x.domain()),
                            composite ? "composite" : "atomic",
                            x.unit(),
                            x.format(),
                            !composite && c.get().additivity() == Additivity.ADDITIVE,
                            x.description(),
                            m.datasetsOf(x.key())));
        }
        List<PanelDimension> dims =
                m.dimensions().stream()
                        .filter(d -> SemanticSearch.visible(m, d.domain(), scope))
                        .map(d ->
                                new PanelDimension(
                                        d.key(),
                                        d.name(),
                                        d.domain(),
                                        d.parent(),
                                        child(m, d.key()),
                                        datasetsWith(m, d)))
                        .toList();
        return new FieldPanel(datasets, metrics, dims, AnalysisLayout.GRAINS);
    }

    /** The metric's default caliber, when it has one. */
    static Optional<MetricCaliber> live(SemanticModel m, Metric x) {
        String def = x.defaultCaliber();
        return def == null || Boolean.TRUE.equals(x.offline()) ? Optional.empty() : m.caliber(def);
    }

    /**
     * Why a dimension cannot go with the metrics, or empty when it can: every dataset a metric is
     * computed on must have the dimension.
     */
    public static Optional<String> incompatible(
            SemanticModel m, List<String> metrics, String dimension) {
        String dimName = m.dimension(dimension).map(Dimension::name).orElse(dimension);
        for (String key : metrics) {
            for (String ds : m.datasetsOf(key)) {
                Dataset d = m.dataset(ds).orElse(null);
                if (d != null && d.fieldForDimension(dimension).isEmpty()) {
                    String name = m.metric(key).map(Metric::name).orElse(key);
                    return Optional.of("「" + name + "」的数据集「" + d.name() + "」没有「" + dimName + "」");
                }
            }
        }
        return Optional.empty();
    }

    private static @Nullable String child(SemanticModel m, String key) {
        return m.dimensions().stream()
                .filter(d -> key.equals(d.parent()))
                .map(Dimension::key)
                .findFirst()
                .orElse(null);
    }

    private static List<String> datasetsWith(SemanticModel m, Dimension d) {
        return m.datasets().stream()
                .filter(ds -> ds.fieldForDimension(d.key()).isPresent())
                .map(Dataset::key)
                .toList();
    }
}
