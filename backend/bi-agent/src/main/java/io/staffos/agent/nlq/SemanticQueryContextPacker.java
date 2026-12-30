package io.staffos.agent.nlq;

import io.staffos.common.Scope;
import io.staffos.semantic.model.Dataset;
import io.staffos.semantic.model.Dataset.DatasetField;
import io.staffos.semantic.model.Dimension;
import io.staffos.semantic.model.Enums.VerifiedQueryStatus;
import io.staffos.semantic.model.FieldFilter;
import io.staffos.semantic.model.Metric;
import io.staffos.semantic.model.MetricCaliber;
import io.staffos.semantic.model.SemanticModel;
import io.staffos.semantic.model.VerifiedQuery;
import io.staffos.semantic.service.SemanticSearch;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;

/**
 * Deterministic multi-channel context packer for {@link LlmQuestionParser}.
 *
 * <p>Avoids attention dilution on large catalogs by selecting top-K metrics, their aligned dataset
 * dimensions, tenant-scoped verified query examples, and sanitized caliber summaries. Small
 * catalogs (at most {@link #COMPACT_METRIC_THRESHOLD} queryable metrics) keep all visible entries
 * while still attaching enriched evidence.
 */
public final class SemanticQueryContextPacker {

    /** Catalogs at or below this size retain every queryable metric while enriching evidence. */
    public static final int COMPACT_METRIC_THRESHOLD = 20;

    public static final int MAX_RECALLED_METRICS = 15;
    public static final int MAX_RECALLED_DIMENSIONS = 24;
    public static final int MAX_VERIFIED_EXAMPLES = 3;
    public static final int MAX_VALUES_PER_DIMENSION = 12;
    private static final int SENSITIVE_LEVEL = 2;

    private final int compactMetricThreshold;
    private final SemanticSearch search = new SemanticSearch();

    public SemanticQueryContextPacker() {
        this(COMPACT_METRIC_THRESHOLD);
    }

    SemanticQueryContextPacker(int compactMetricThreshold) {
        this.compactMetricThreshold = Math.max(1, compactMetricThreshold);
    }

    public record ContextPackage(
            List<MetricEvidence> metrics,
            List<DimensionEvidence> dimensions,
            List<VerifiedExample> verifiedExamples,
            List<String> recallTraces,
            boolean compacted) {}

    public record MetricEvidence(
            String key,
            String name,
            List<String> synonyms,
            String datasetKey,
            String unit,
            String additivity,
            String scenario,
            String filterSummary,
            String recallSource) {}

    public record DimensionEvidence(
            String key, String name, List<String> sampleValues, String fallbackNote) {}

    public record VerifiedExample(String question, String semanticQueryJson) {}

    /** Packs deterministic evidence for {@code question} within {@code scope}. */
    public ContextPackage pack(
            String question,
            SemanticModel all,
            Scope scope,
            @Nullable ContextRecallBridge recallBridge) {
        SemanticModel model = all.forTenant(scope.tenant());
        ContextRecallBridge bridge =
                recallBridge == null ? ContextRecallBridge.empty() : recallBridge;
        String text = question == null ? "" : question.strip();

        Map<String, Metric> queryableMetrics = queryableMetrics(model, scope);
        Map<String, Dimension> visibleDimensions = visibleDimensions(model, scope);
        boolean compacted = queryableMetrics.size() > compactMetricThreshold;

        List<String> traces = new ArrayList<>();
        Map<String, String> selectedMetrics = new LinkedHashMap<>();
        Set<String> mentionedDimensions = new LinkedHashSet<>();
        collectLexicalHits(
                text,
                model,
                scope,
                queryableMetrics,
                visibleDimensions,
                selectedMetrics,
                mentionedDimensions,
                traces);
        collectBridgeMetrics(text, model, scope, bridge, queryableMetrics, selectedMetrics, traces);
        fillRemainingMetrics(text, compacted, queryableMetrics, selectedMetrics);

        Set<String> alignedDatasets = new LinkedHashSet<>();
        List<MetricEvidence> metricEvidences =
                buildMetricEvidences(model, queryableMetrics, selectedMetrics, alignedDatasets);

        Set<String> selectedDimKeys =
                selectDimensions(
                        model,
                        scope,
                        compacted,
                        mentionedDimensions,
                        alignedDatasets,
                        visibleDimensions);
        List<DimensionEvidence> dimensionEvidences =
                buildDimensionEvidences(model, scope, bridge, visibleDimensions, selectedDimKeys);

        List<VerifiedExample> examples =
                recallVerifiedExamples(
                        text, model, scope, queryableMetrics, bridge, visibleDimensions);
        if (!examples.isEmpty()) {
            traces.add("verified:examples:" + examples.size());
        }

        return new ContextPackage(
                List.copyOf(metricEvidences),
                List.copyOf(dimensionEvidences),
                List.copyOf(examples),
                List.copyOf(traces),
                compacted);
    }

    /** Renders the packed evidence into the prompt catalog section. */
    public String render(ContextPackage pack) {
        StringBuilder out = new StringBuilder();
        out.append("指标：\n");
        for (MetricEvidence m : pack.metrics()) {
            appendMetricLine(out, m);
        }
        out.append("\n维度：\n");
        for (DimensionEvidence d : pack.dimensions()) {
            appendDimensionLine(out, d);
        }
        if (!pack.verifiedExamples().isEmpty()) {
            out.append("\n参考已验证问句（仅作语义表达参考）：\n");
            for (VerifiedExample ex : pack.verifiedExamples()) {
                out.append("- 问：")
                        .append(ex.question())
                        .append(" => ")
                        .append(ex.semanticQueryJson());
                out.append("\n");
            }
        }
        return out.toString();
    }

    private static void appendMetricLine(StringBuilder out, MetricEvidence m) {
        out.append("- ").append(m.key()).append("：").append(m.name());
        if (!m.synonyms().isEmpty()) {
            out.append("（").append(String.join("、", m.synonyms())).append("）");
        }
        List<String> meta = new ArrayList<>();
        if (!m.datasetKey().isBlank()) {
            meta.add("数据集=" + m.datasetKey());
        }
        if (!m.additivity().isBlank()) {
            meta.add("可加性=" + m.additivity());
        }
        if (!m.unit().isBlank()) {
            meta.add("单位=" + m.unit());
        }
        if (!m.scenario().isBlank()) {
            meta.add("口径=" + m.scenario());
        }
        if (!m.filterSummary().isBlank()) {
            meta.add("内置条件=" + m.filterSummary());
        }
        if (!meta.isEmpty()) {
            out.append(" [").append(String.join("；", meta)).append("]");
        }
        out.append("\n");
    }

    private static void appendDimensionLine(StringBuilder out, DimensionEvidence d) {
        out.append("- ").append(d.key()).append("：").append(d.name());
        if (!d.sampleValues().isEmpty()) {
            out.append("，取值：").append(String.join("、", d.sampleValues()));
        }
        if (!d.fallbackNote().isBlank()) {
            out.append("（").append(d.fallbackNote()).append("）");
        }
        out.append("\n");
    }

    private static Map<String, Metric> queryableMetrics(SemanticModel model, Scope scope) {
        Map<String, Metric> out = new LinkedHashMap<>();
        model.metrics().stream()
                .filter(m -> SemanticSearch.queryable(model, m, scope))
                .sorted(Comparator.comparing(Metric::key))
                .forEach(m -> out.put(m.key(), m));
        return out;
    }

    private static Map<String, Dimension> visibleDimensions(SemanticModel model, Scope scope) {
        Map<String, Dimension> out = new LinkedHashMap<>();
        model.dimensions().stream()
                .filter(d -> SemanticSearch.visible(model, d.domain(), scope))
                .sorted(Comparator.comparing(Dimension::key))
                .forEach(d -> out.put(d.key(), d));
        return out;
    }

    private void collectLexicalHits(
            String text,
            SemanticModel model,
            Scope scope,
            Map<String, Metric> queryableMetrics,
            Map<String, Dimension> visibleDimensions,
            Map<String, String> selectedMetrics,
            Set<String> mentionedDimensions,
            List<String> traces) {
        if (text.isEmpty()) {
            return;
        }
        for (SemanticSearch.Hit hit : search.mentions(model, text, scope)) {
            if (hit.kind() == SemanticSearch.Kind.METRIC
                    && queryableMetrics.containsKey(hit.key())) {
                selectedMetrics.putIfAbsent(hit.key(), "lexical");
                traces.add("lexical:metric:" + hit.key());
            } else if ((hit.kind() == SemanticSearch.Kind.DIMENSION
                            || hit.kind() == SemanticSearch.Kind.DIMENSION_VALUE)
                    && visibleDimensions.containsKey(hit.key())) {
                mentionedDimensions.add(hit.key());
                traces.add("lexical:dimension:" + hit.key());
            }
        }
    }

    private static void collectBridgeMetrics(
            String text,
            SemanticModel model,
            Scope scope,
            ContextRecallBridge bridge,
            Map<String, Metric> queryableMetrics,
            Map<String, String> selectedMetrics,
            List<String> traces) {
        if (text.isEmpty()) {
            return;
        }
        for (String key : bridge.multilingual(model, scope, text)) {
            if (selectedMetrics.size() < MAX_RECALLED_METRICS
                    && queryableMetrics.containsKey(key)
                    && selectedMetrics.putIfAbsent(key, "multilingual") == null) {
                traces.add("multilingual:metric:" + key);
            }
        }
        for (String key : bridge.recommendMetrics(model, scope, text)) {
            if (queryableMetrics.containsKey(key)
                    && selectedMetrics.size() < MAX_RECALLED_METRICS) {
                if (selectedMetrics.putIfAbsent(key, "discovery") == null) {
                    traces.add("discovery:metric:" + key);
                }
            }
        }
    }

    private static void fillRemainingMetrics(
            String text,
            boolean compacted,
            Map<String, Metric> queryableMetrics,
            Map<String, String> selectedMetrics) {
        if (!compacted) {
            for (String key : queryableMetrics.keySet()) {
                selectedMetrics.putIfAbsent(key, "catalog");
            }
            return;
        }
        if (selectedMetrics.size() >= MAX_RECALLED_METRICS) {
            return;
        }
        List<Metric> remaining =
                queryableMetrics.values().stream()
                        .filter(m -> !selectedMetrics.containsKey(m.key()))
                        .sorted(
                                Comparator.<Metric>comparingDouble(m -> tokenOverlap(text, m))
                                        .reversed()
                                        .thenComparing(Metric::key))
                        .toList();
        for (Metric m : remaining) {
            if (selectedMetrics.size() >= MAX_RECALLED_METRICS) {
                break;
            }
            selectedMetrics.put(m.key(), "fallback");
        }
    }

    private static List<MetricEvidence> buildMetricEvidences(
            SemanticModel model,
            Map<String, Metric> queryableMetrics,
            Map<String, String> selectedMetrics,
            Set<String> alignedDatasets) {
        List<MetricEvidence> out = new ArrayList<>();
        for (Map.Entry<String, String> entry : selectedMetrics.entrySet()) {
            Metric metric = queryableMetrics.get(entry.getKey());
            if (metric == null) {
                continue;
            }
            MetricCaliber caliber = defaultCaliber(model, metric);
            String datasetKey =
                    caliber == null || caliber.dataset() == null ? "" : caliber.dataset();
            if (!datasetKey.isEmpty()) {
                alignedDatasets.add(datasetKey);
            }
            alignedDatasets.addAll(model.datasetsOf(metric.key()));
            out.add(
                    new MetricEvidence(
                            metric.key(),
                            metric.name(),
                            metric.synonyms(),
                            datasetKey,
                            metric.unit() == null ? "" : metric.unit(),
                            caliber == null || caliber.additivity() == null
                                    ? ""
                                    : caliber.additivity().name().toLowerCase(Locale.ROOT),
                            caliber == null || caliber.scenario() == null ? "" : caliber.scenario(),
                            summarizeFilters(model, caliber),
                            entry.getValue()));
        }
        return out;
    }

    private static Set<String> selectDimensions(
            SemanticModel model,
            Scope scope,
            boolean compacted,
            Set<String> mentionedDimensions,
            Set<String> alignedDatasets,
            Map<String, Dimension> visibleDimensions) {
        Set<String> selected = new LinkedHashSet<>(mentionedDimensions);
        for (String dsKey : alignedDatasets) {
            model.dataset(dsKey)
                    .ifPresent(ds ->
                            addDatasetDimensions(
                                    ds, scope, compacted, visibleDimensions, selected));
        }
        if (!compacted) {
            selected.addAll(visibleDimensions.keySet());
            return selected;
        }
        for (String key : visibleDimensions.keySet()) {
            if (selected.size() >= MAX_RECALLED_DIMENSIONS) {
                break;
            }
            selected.add(key);
        }
        return selected;
    }

    private static void addDatasetDimensions(
            Dataset ds,
            Scope scope,
            boolean compacted,
            Map<String, Dimension> visibleDimensions,
            Set<String> selected) {
        for (DatasetField field : ds.fields()) {
            if (field.dimension() != null
                    && visibleDimensions.containsKey(field.dimension())
                    && field.sensitivity() <= scope.clearance()) {
                if (!compacted || selected.size() < MAX_RECALLED_DIMENSIONS) {
                    selected.add(field.dimension());
                }
            }
        }
    }

    private static List<DimensionEvidence> buildDimensionEvidences(
            SemanticModel model,
            Scope scope,
            ContextRecallBridge bridge,
            Map<String, Dimension> visibleDimensions,
            Set<String> selectedDimKeys) {
        Set<String> sensitiveDimensions = sensitiveDimensions(model);
        Map<String, String> notes = bridge.fallbackNotes(model, scope, selectedDimKeys);
        List<DimensionEvidence> out = new ArrayList<>();
        for (String key : selectedDimKeys) {
            Dimension dim = visibleDimensions.get(key);
            if (dim == null) {
                continue;
            }
            boolean sensitive = sensitiveDimensions.contains(key);
            List<String> values =
                    sensitive
                            ? List.of()
                            : dim.values().stream()
                                    .map(Dimension.DimensionValue::value)
                                    .limit(MAX_VALUES_PER_DIMENSION)
                                    .toList();
            String fallbackNote = sensitive ? "" : notes.getOrDefault(key, "");
            out.add(new DimensionEvidence(dim.key(), dim.name(), values, fallbackNote));
        }
        return out;
    }

    private List<VerifiedExample> recallVerifiedExamples(
            String text,
            SemanticModel model,
            Scope scope,
            Map<String, Metric> queryableMetrics,
            ContextRecallBridge bridge,
            Map<String, Dimension> visibleDimensions) {
        if (text.isEmpty()) {
            return List.of();
        }
        Set<String> queryBigrams = bigrams(text);
        var sensitive = sensitiveDimensions(model);
        return model.verifiedQueries(scope.tenant()).stream()
                .filter(vq -> vq.status() == VerifiedQueryStatus.ACTIVE)
                .filter(vq ->
                        !vq.metrics().isEmpty()
                                && queryableMetrics.keySet().containsAll(vq.metrics()))
                .map(vq -> Map.entry(vq, jaccard(queryBigrams, bigrams(vq.question()))))
                .filter(e -> e.getValue() >= 0.15)
                .sorted(
                        Comparator.<Map.Entry<VerifiedQuery, Double>>comparingDouble(
                                        Map.Entry::getValue)
                                .reversed()
                                .thenComparing(e -> e.getKey().id()))
                .limit(MAX_VERIFIED_EXAMPLES)
                .filter(e -> {
                    try {
                        var vq = e.getKey();
                        var q = new io.staffos.query.protocol.QueryParser().parse(vq.query());
                        // 不能把历史取值、敏感维度或限定范围外的示例交给模型。
                        var sources =
                                q.metrics().stream()
                                        .flatMap(m -> model.datasetsOf(m.metric()).stream())
                                        .collect(Collectors.toSet());
                        return q.filters() == null
                                && q.having() == null
                                && !sources.isEmpty()
                                && (q.dataset() == null || sources.equals(Set.of(q.dataset())))
                                && q.metrics().stream()
                                        .allMatch(m ->
                                                queryableMetrics.containsKey(m.metric())
                                                        && vq.metrics().contains(m.metric())
                                                        && m.projection() == null)
                                && q.dimensions().stream()
                                        .allMatch(d -> vq.dimensions().contains(d.dimension()))
                                && vq.dimensions().stream()
                                        .allMatch(k ->
                                                visibleDimensions.containsKey(k)
                                                        && !sensitive.contains(k)
                                                        && sources.stream()
                                                                .allMatch(ds ->
                                                                        model.dataset(ds)
                                                                                .flatMap(x ->
                                                                                        x
                                                                                                .fieldForDimension(
                                                                                                        k))
                                                                                .filter(f ->
                                                                                        f
                                                                                                        .sensitivity()
                                                                                                <= scope
                                                                                                        .clearance())
                                                                                .isPresent()))
                                && bridge.allowsExample(model, scope, q);
                    } catch (io.staffos.common.BiException invalid) {
                        return false;
                    }
                })
                .map(e -> new VerifiedExample(e.getKey().question(), e.getKey().query()))
                .toList();
    }

    private static @Nullable MetricCaliber defaultCaliber(SemanticModel model, Metric metric) {
        if (metric.defaultCaliber() == null) {
            return null;
        }
        return model.caliber(metric.defaultCaliber()).orElse(null);
    }

    private static String summarizeFilters(SemanticModel model, @Nullable MetricCaliber caliber) {
        if (caliber == null || caliber.filters().isEmpty()) {
            return "";
        }
        Dataset dataset =
                caliber.dataset() == null ? null : model.dataset(caliber.dataset()).orElse(null);
        List<String> parts = new ArrayList<>();
        for (FieldFilter f : caliber.filters()) {
            String label = f.field();
            if (dataset != null) {
                var field = dataset.field(f.field());
                if (field.isPresent() && field.get().sensitivity() >= SENSITIVE_LEVEL) {
                    continue;
                }
                if (field.isPresent() && !field.get().description().isBlank()) {
                    label = field.get().description();
                }
            }
            String vals = f.values().stream().map(String::valueOf).collect(Collectors.joining("/"));
            parts.add(label + " " + f.op() + (vals.isEmpty() ? "" : " " + vals));
        }
        return String.join(" 且 ", parts);
    }

    private static Set<String> sensitiveDimensions(SemanticModel model) {
        Set<String> out = new LinkedHashSet<>();
        for (Dataset ds : model.datasets()) {
            for (DatasetField f : ds.fields()) {
                if (f.dimension() != null && f.sensitivity() >= SENSITIVE_LEVEL) {
                    out.add(f.dimension());
                }
            }
        }
        return out;
    }

    private static double tokenOverlap(String question, Metric metric) {
        if (question.isEmpty()) {
            return 0.0;
        }
        Set<String> q = bigrams(question);
        double best = jaccard(q, bigrams(metric.name()));
        for (String syn : metric.synonyms()) {
            best = Math.max(best, jaccard(q, bigrams(syn)));
        }
        return best;
    }

    private static Set<String> bigrams(String text) {
        String norm = text.toLowerCase(Locale.ROOT).replaceAll("[\\s\\p{Punct}，。？！、（）]+", "");
        Set<String> out = new LinkedHashSet<>();
        if (norm.length() <= 1) {
            if (!norm.isEmpty()) {
                out.add(norm);
            }
            return out;
        }
        for (int i = 0; i < norm.length() - 1; i++) {
            out.add(norm.substring(i, i + 2));
        }
        return out;
    }

    private static double jaccard(Set<String> a, Set<String> b) {
        if (a.isEmpty() || b.isEmpty()) {
            return 0.0;
        }
        int inter = 0;
        for (String item : a) {
            if (b.contains(item)) {
                inter++;
            }
        }
        return inter == 0 ? 0.0 : (double) inter / (a.size() + b.size() - inter);
    }
}
