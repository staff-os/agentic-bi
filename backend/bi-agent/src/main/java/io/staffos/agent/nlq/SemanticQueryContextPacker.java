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
      String question, SemanticModel all, Scope scope, @Nullable ContextRecallBridge recallBridge) {
    SemanticModel model = all.forTenant(scope.tenant());
    ContextRecallBridge bridge = recallBridge == null ? ContextRecallBridge.empty() : recallBridge;
    String text = question == null ? "" : question.strip();

    Map<String, Metric> queryableMetrics = new LinkedHashMap<>();
    model.metrics().stream()
        .filter(m -> SemanticSearch.queryable(model, m, scope))
        .sorted(Comparator.comparing(Metric::key))
        .forEach(m -> queryableMetrics.put(m.key(), m));

    Map<String, Dimension> visibleDimensions = new LinkedHashMap<>();
    model.dimensions().stream()
        .filter(d -> SemanticSearch.visible(model, d.domain(), scope))
        .sorted(Comparator.comparing(Dimension::key))
        .forEach(d -> visibleDimensions.put(d.key(), d));

    boolean compacted = queryableMetrics.size() > compactMetricThreshold;
    List<String> traces = new ArrayList<>();

    // Channel 1: lexical mentions (metrics, dimensions, values).
    List<SemanticSearch.Hit> mentions =
        text.isEmpty() ? List.of() : search.mentions(model, text, scope);
    Map<String, String> selectedMetrics = new LinkedHashMap<>();
    Set<String> mentionedDimensions = new LinkedHashSet<>();
    for (SemanticSearch.Hit hit : mentions) {
      if (hit.kind() == SemanticSearch.Kind.METRIC && queryableMetrics.containsKey(hit.key())) {
        selectedMetrics.putIfAbsent(hit.key(), "lexical");
        traces.add("lexical:metric:" + hit.key());
      } else if ((hit.kind() == SemanticSearch.Kind.DIMENSION
              || hit.kind() == SemanticSearch.Kind.DIMENSION_VALUE)
          && visibleDimensions.containsKey(hit.key())) {
        mentionedDimensions.add(hit.key());
        traces.add("lexical:dimension:" + hit.key());
      }
    }

    // Channel 2: bridge recommendations (Discovery / Hints / CatalogGraph).
    if (!text.isEmpty()) {
      for (String key : bridge.recommendMetrics(model, scope, text)) {
        if (queryableMetrics.containsKey(key) && selectedMetrics.size() < MAX_RECALLED_METRICS) {
          if (selectedMetrics.putIfAbsent(key, "discovery") == null) {
            traces.add("discovery:metric:" + key);
          }
        }
      }
    }

    // Fill remaining slots deterministically.
    if (!compacted) {
      for (String key : queryableMetrics.keySet()) {
        selectedMetrics.putIfAbsent(key, "catalog");
      }
    } else if (selectedMetrics.size() < MAX_RECALLED_METRICS) {
      // Score remaining metrics by shared dataset or bigram overlap with the question.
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

    // Build metric evidence list and gather aligned datasets.
    Set<String> alignedDatasets = new LinkedHashSet<>();
    List<MetricEvidence> metricEvidences = new ArrayList<>();
    for (Map.Entry<String, String> entry : selectedMetrics.entrySet()) {
      Metric metric = queryableMetrics.get(entry.getKey());
      if (metric == null) {
        continue;
      }
      MetricCaliber caliber = defaultCaliber(model, metric);
      String datasetKey = caliber == null || caliber.dataset() == null ? "" : caliber.dataset();
      if (!datasetKey.isEmpty()) {
        alignedDatasets.add(datasetKey);
      }
      for (String ds : model.datasetsOf(metric.key())) {
        alignedDatasets.add(ds);
      }
      metricEvidences.add(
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

    // Channel 3: aligned dataset dimensions + mentioned dimensions.
    Set<String> selectedDimKeys = new LinkedHashSet<>(mentionedDimensions);
    for (String dsKey : alignedDatasets) {
      model
          .dataset(dsKey)
          .ifPresent(ds -> {
            for (DatasetField field : ds.fields()) {
              if (field.dimension() != null
                  && visibleDimensions.containsKey(field.dimension())
                  && field.sensitivity() <= scope.clearance()) {
                if (!compacted || selectedDimKeys.size() < MAX_RECALLED_DIMENSIONS) {
                  selectedDimKeys.add(field.dimension());
                }
              }
            }
          });
    }
    if (!compacted) {
      selectedDimKeys.addAll(visibleDimensions.keySet());
    } else if (selectedDimKeys.size() < MAX_RECALLED_DIMENSIONS) {
      for (String key : visibleDimensions.keySet()) {
        if (selectedDimKeys.size() >= MAX_RECALLED_DIMENSIONS) {
          break;
        }
        selectedDimKeys.add(key);
      }
    }

    Set<String> sensitiveDimensions = sensitiveDimensions(model);
    Map<String, String> notes = bridge.fallbackNotes(scope.tenant(), selectedDimKeys);
    List<DimensionEvidence> dimensionEvidences = new ArrayList<>();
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
      dimensionEvidences.add(new DimensionEvidence(dim.key(), dim.name(), values, fallbackNote));
    }

    // Channel 4: tenant-scoped verified query examples (only active and queryable by scope).
    List<VerifiedExample> examples = recallVerifiedExamples(text, model, scope, queryableMetrics);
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
      out.append("- ").append(m.key()).append("：").append(m.name());
      if (!m.synonyms().isEmpty()) {
        out.append("（").append(String.join("、", m.synonyms())).append("）");
      }
      List<String> meta = new ArrayList<>();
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
    out.append("\n维度：\n");
    for (DimensionEvidence d : pack.dimensions()) {
      out.append("- ").append(d.key()).append("：").append(d.name());
      if (!d.sampleValues().isEmpty()) {
        out.append("，取值：").append(String.join("、", d.sampleValues()));
      }
      if (!d.fallbackNote().isBlank()) {
        out.append("（").append(d.fallbackNote()).append("）");
      }
      out.append("\n");
    }
    if (!pack.verifiedExamples().isEmpty()) {
      out.append("\n参考已验证问句（仅作语义表达参考）：\n");
      for (VerifiedExample ex : pack.verifiedExamples()) {
        out.append("- 问：").append(ex.question()).append(" => ").append(ex.semanticQueryJson());
        out.append("\n");
      }
    }
    return out.toString();
  }

  private List<VerifiedExample> recallVerifiedExamples(
      String text, SemanticModel model, Scope scope, Map<String, Metric> queryableMetrics) {
    if (text.isEmpty()) {
      return List.of();
    }
    Set<String> queryBigrams = bigrams(text);
    return model.verifiedQueries(scope.tenant()).stream()
        .filter(vq -> vq.status() == VerifiedQueryStatus.ACTIVE)
        .filter(
            vq -> !vq.metrics().isEmpty() && queryableMetrics.keySet().containsAll(vq.metrics()))
        .map(vq -> Map.entry(vq, jaccard(queryBigrams, bigrams(vq.question()))))
        .filter(e -> e.getValue() >= 0.15)
        .sorted(
            Comparator.<Map.Entry<VerifiedQuery, Double>>comparingDouble(Map.Entry::getValue)
                .reversed()
                .thenComparing(e -> e.getKey().id()))
        .limit(MAX_VERIFIED_EXAMPLES)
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
