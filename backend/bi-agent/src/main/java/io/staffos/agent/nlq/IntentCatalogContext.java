package io.staffos.agent.nlq;

import io.staffos.common.Scope;
import io.staffos.query.QueryService;
import io.staffos.query.protocol.SemanticQuery;
import io.staffos.semantic.model.Dataset;
import io.staffos.semantic.model.Dataset.DatasetField;
import io.staffos.semantic.model.Dimension;
import io.staffos.semantic.model.Enums.Additivity;
import io.staffos.semantic.model.Enums.AggFunction;
import io.staffos.semantic.model.Enums.SemanticType;
import io.staffos.semantic.model.FieldFilter;
import io.staffos.semantic.model.Metric;
import io.staffos.semantic.model.MetricCaliber;
import io.staffos.semantic.model.SemanticModel;
import io.staffos.semantic.service.SemanticSearch;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;

/**
 * 面向大模型结构化意图解析的授权目录上下文构造器。
 *
 * <p>按数据集组织当前用户可见的指标、维度、可做单条记录筛选的数值字段、脱敏/低基数维度样例值与跨事实共享维度， 严守租户隔离、列密级保护（密级 >= 2
 * 绝不采样原值）及备注类自由文本不盲采约束。
 */
final class IntentCatalogContext {
    private static final int FULL_CATALOG_METRIC_LIMIT = 60;
    private static final int MAX_DATASETS_WHEN_LARGE = 16;
    private static final int MAX_LIVE_VALUES_SHOWN = 14;
    private static final int MAX_CARDINALITY_FOR_PROMPT = 36;
    private static final int SENSITIVE_LEVEL = 2;
    private static final long SAMPLE_BUDGET_NANOS = TimeUnit.MILLISECONDS.toNanos(1200);

    private IntentCatalogContext() {}

    /** 按数据集渲染当前权限范围内的完整语义目录证据。 */
    static String render(
            String question,
            SemanticModel all,
            Scope scope,
            QueryService queries,
            SemanticQueryContextPacker packer,
            ContextRecallBridge recallBridge,
            @Nullable QuestionFrame previous) {
        SemanticModel model = all.forTenant(scope.tenant());
        Map<String, Metric> queryableMetrics = queryableMetrics(model, scope);
        Map<String, Dimension> visibleDimensions = visibleDimensions(model, scope);
        List<Dataset> selectedDatasets =
                selectDatasets(question, model, scope, queryableMetrics, recallBridge, previous);

        Map<String, List<Metric>> metricsByDataset = new LinkedHashMap<>();
        List<Metric> compositeMetrics = new ArrayList<>();
        List<Metric> orphanMetrics = new ArrayList<>();
        Set<String> selectedDatasetKeys =
                selectedDatasets.stream().map(Dataset::key).collect(Collectors.toSet());
        for (Dataset ds : selectedDatasets) {
            metricsByDataset.put(ds.key(), new ArrayList<>());
        }
        placeMetrics(
                queryableMetrics.values(),
                model,
                selectedDatasetKeys,
                metricsByDataset,
                compositeMetrics,
                orphanMetrics);

        Set<String> sensitiveDims = sensitiveDimensions(model);
        // 兜底码统计和已验证问句都是整表证据，不能用完整数据的画像提示局部授权用户。
        Set<String> unrestricted = new LinkedHashSet<>();
        metricsByDataset.forEach((key, metrics) -> {
            if (!metrics.isEmpty()
                    && queries.coversScope(model, metrics.getFirst().key(), scope, Map.of())) {
                unrestricted.add(key);
            }
        });
        Map<String, String> fallbackNotes =
                notes(model, scope, unrestricted, visibleDimensions, sensitiveDims, recallBridge);
        long sampleDeadline = System.nanoTime() + SAMPLE_BUDGET_NANOS;

        RenderEnv env =
                new RenderEnv(
                        model,
                        scope,
                        queries,
                        visibleDimensions,
                        sensitiveDims,
                        unrestricted,
                        fallbackNotes,
                        sampleDeadline);
        StringBuilder out = new StringBuilder();
        out.append("授权语义目录（仅可使用下列数据集、指标、维度和字段 key）：\n");
        for (Dataset ds : selectedDatasets) {
            List<Metric> dsMetrics = metricsByDataset.getOrDefault(ds.key(), List.of());
            if (dsMetrics.isEmpty()) {
                continue;
            }
            appendDataset(out, ds, dsMetrics, env);
        }
        if (!compositeMetrics.isEmpty()) {
            out.append("\n复合指标（基于已发布指标组合计算，可直接使用其 key）：\n");
            for (Metric m : compositeMetrics) {
                appendMetric(out, m, env);
            }
        }
        if (!orphanMetrics.isEmpty()) {
            out.append("\n指标：\n");
            for (Metric m : orphanMetrics) {
                appendMetric(out, m, env);
            }
        }

        appendSharedDimensions(out, selectedDatasets, metricsByDataset, env);

        appendExamples(out, question, packer, env, recallBridge);
        return out.toString();
    }

    /** 同一维度可能绑定多个来源。无法唯一确定所属数据集时不发送整表画像。 */
    private static Map<String, String> notes(
            SemanticModel model,
            Scope scope,
            Set<String> unrestricted,
            Map<String, Dimension> dimensions,
            Set<String> sensitive,
            ContextRecallBridge bridge) {
        Set<String> eligible = new LinkedHashSet<>();
        Set<String> seen = new LinkedHashSet<>();
        for (var ds : model.datasets()) {
            for (var f : ds.fields()) {
                String key = f.dimension();
                if (key == null) {
                    continue;
                }
                if (!seen.add(key)) {
                    eligible.remove(key);
                    continue;
                }
                var dim = dimensions.get(key);
                if (dim != null
                        && unrestricted.contains(ds.key())
                        && !sensitive.contains(key)
                        && f.sensitivity() <= scope.clearance()
                        && !f.calculated()
                        && f.alias().equals(ds.baseAlias())
                        && !isFreeTextNote(key, dim.name())) {
                    eligible.add(key);
                }
            }
        }
        if (eligible.isEmpty()) {
            return Map.of();
        }
        var provided = bridge.fallbackNotes(model, scope, Set.copyOf(eligible));
        Map<String, String> result = new LinkedHashMap<>();
        eligible.forEach(k -> result.put(k, provided.getOrDefault(k, "")));
        return result;
    }

    /** 只提示经外发许可并在当前权限下试编译的指标与分组组合，不转发历史原文或原始 JSON。 */
    private static void appendExamples(
            StringBuilder out,
            String question,
            SemanticQueryContextPacker packer,
            RenderEnv env,
            ContextRecallBridge bridge) {
        if (env.unrestricted().isEmpty()) {
            return;
        }
        var examples =
                new ContextRecallBridge() {
                    @Override
                    public boolean allowsExample(
                            SemanticModel model, Scope scope, SemanticQuery query) {
                        if (query.dimensions().stream()
                                        .anyMatch(d -> {
                                            var dim = env.visibleDimensions().get(d.dimension());
                                            return dim == null
                                                    || isFreeTextNote(dim.key(), dim.name());
                                        })
                                || !bridge.allowsExample(model, scope, query)) {
                            return false;
                        }
                        var plan = env.queries().compile(query, model, scope);
                        return plan.masks().isEmpty()
                                && plan.rowFilters().isEmpty()
                                && !plan.datasets().isEmpty()
                                && env.unrestricted().containsAll(plan.datasets());
                    }
                };
        var packed = packer.pack(question, env.model(), env.scope(), examples);
        if (!packed.verifiedExamples().isEmpty()) {
            out.append("\n参考已验证问句的指标与分组组合：\n");
            for (var ex : packed.verifiedExamples()) {
                var query = env.queries().parser().parse(ex.semanticQueryJson());
                out.append("- 指标：")
                        .append(
                                query.metrics().stream()
                                        .map(SemanticQuery.MetricRef::metric)
                                        .toList())
                        .append("，分组：")
                        .append(
                                query.dimensions().stream()
                                        .map(SemanticQuery.DimensionRef::dimension)
                                        .toList())
                        .append('\n');
            }
        }
    }

    private static void placeMetrics(
            Collection<Metric> metrics,
            SemanticModel model,
            Set<String> selectedDatasetKeys,
            Map<String, List<Metric>> metricsByDataset,
            List<Metric> compositeMetrics,
            List<Metric> orphanMetrics) {
        for (Metric metric : metrics) {
            MetricCaliber caliber = defaultCaliber(model, metric);
            String dsKey = caliber == null ? null : caliber.dataset();
            if (dsKey != null && !dsKey.isBlank() && metricsByDataset.containsKey(dsKey)) {
                metricsByDataset.get(dsKey).add(metric);
                continue;
            }
            if (selectedDatasetKeys.isEmpty()) {
                orphanMetrics.add(metric);
                continue;
            }
            List<String> backing =
                    model.datasetsOf(metric.key()).stream()
                            .filter(metricsByDataset::containsKey)
                            .distinct()
                            .toList();
            if (backing.size() == 1) {
                metricsByDataset.get(backing.getFirst()).add(metric);
            } else if (!backing.isEmpty() || (dsKey == null || dsKey.isBlank())) {
                compositeMetrics.add(metric);
            }
        }
    }

    /** 判断字段或维度是否为自由文本备注类（不应在全库做盲目子串实体猜词）。 */
    static boolean isFreeTextNote(String key, String name) {
        String lowerKey = key.toLowerCase(Locale.ROOT);
        String lowerName = name.toLowerCase(Locale.ROOT);
        return lowerKey.endsWith("_remarks")
                || lowerKey.endsWith("_remark")
                || lowerKey.endsWith("_notes")
                || lowerKey.endsWith("_note")
                || lowerKey.endsWith("_memo")
                || lowerKey.endsWith("_comment")
                || lowerKey.equals("remarks")
                || lowerKey.equals("remark")
                || lowerKey.equals("notes")
                || lowerKey.equals("note")
                || lowerKey.equals("memo")
                || lowerName.equals("备注")
                || lowerName.equals("附注")
                || lowerName.equals("说明")
                || lowerName.endsWith("备注");
    }

    private record RenderEnv(
            SemanticModel model,
            Scope scope,
            QueryService queries,
            Map<String, Dimension> visibleDimensions,
            Set<String> sensitiveDims,
            Set<String> unrestricted,
            Map<String, String> fallbackNotes,
            long sampleDeadline) {}

    private static void appendDataset(
            StringBuilder out, Dataset ds, List<Metric> dsMetrics, RenderEnv env) {
        SemanticModel model = env.model();
        Scope scope = env.scope();
        Map<String, Dimension> visibleDimensions = env.visibleDimensions();
        Set<String> sensitiveDims = env.sensitiveDims();
        Map<String, String> fallbackNotes = env.fallbackNotes();
        QueryService queries = env.queries();
        long sampleDeadline = env.sampleDeadline();
        out.append("\n数据集 ").append(ds.key()).append("：").append(ds.name());
        if (ds.grain() != null && !ds.grain().isBlank()) {
            out.append("（粒度=").append(ds.grain()).append("）");
        }
        out.append('\n');
        out.append("  指标：\n");
        for (Metric m : dsMetrics) {
            appendMetric(out, m, env);
        }
        List<DatasetField> dimFields =
                ds.fields().stream()
                        .filter(f -> f.dimension() != null)
                        .filter(f -> visibleDimensions.containsKey(f.dimension()))
                        .filter(f -> f.sensitivity() <= scope.clearance())
                        .toList();
        if (!dimFields.isEmpty()) {
            out.append("  维度：\n");
            Set<String> emitted = new LinkedHashSet<>();
            for (DatasetField field : dimFields) {
                String dimKey = field.dimension();
                if (dimKey == null || !emitted.add(dimKey)) {
                    continue;
                }
                Dimension dim = visibleDimensions.get(dimKey);
                if (dim == null) {
                    continue;
                }
                boolean sensitive =
                        sensitiveDims.contains(dimKey) || field.sensitivity() >= SENSITIVE_LEVEL;
                boolean freeText = isFreeTextNote(dim.key(), dim.name());
                List<String> samples =
                        sensitive || freeText
                                ? List.of()
                                : sampleValues(dim, ds, model, scope, queries, sampleDeadline);
                String note = sensitive || freeText ? "" : fallbackNotes.getOrDefault(dimKey, "");
                appendDimension(out, dim, samples, note, freeText);
            }
        }
        List<DatasetField> filterableMeasures =
                ds.fields().stream()
                        .filter(f -> f.semanticType() == SemanticType.MEASURE)
                        .filter(f -> f.sensitivity() <= scope.clearance())
                        .filter(f -> !f.calculated())
                        .toList();
        if (!filterableMeasures.isEmpty()) {
            out.append("  可按单条记录数值筛选的字段（仅用于 row_filters 的 gt/gte/lt/lte）：\n");
            for (DatasetField f : filterableMeasures) {
                String unit = metricUnitForField(dsMetrics, model, f.key());
                out.append("    - ")
                        .append(f.key())
                        .append("：")
                        .append(
                                f.description() != null && !f.description().isBlank()
                                        ? f.description()
                                        : f.key());
                if (!unit.isBlank()) {
                    out.append(" [单位=").append(unit).append(']');
                }
                out.append('\n');
            }
        }
    }

    private static void appendMetric(StringBuilder out, Metric m, RenderEnv env) {
        MetricCaliber caliber = defaultCaliber(env.model(), m);
        out.append("    - ").append(m.key()).append("：").append(m.name());
        if (!m.synonyms().isEmpty()) {
            out.append("（").append(String.join("、", m.synonyms())).append("）");
        }
        List<String> meta = new ArrayList<>();
        if (m.unit() != null && !m.unit().isBlank()) {
            meta.add("单位=" + m.unit());
        }
        var agg = caliber == null ? null : caliber.aggregation();
        if (agg != null) {
            meta.add("聚合=" + agg.fn().name());
            String aggField = agg.field();
            if (aggField != null && !aggField.isBlank()) {
                meta.add("字段=" + aggField);
            }
        }
        if (caliber != null && caliber.additivity() != null) {
            meta.add("可加性=" + caliber.additivity().name().toLowerCase(Locale.ROOT));
        }
        String filters = summarizeFilters(env, caliber);
        if (!filters.isBlank()) {
            meta.add("内置条件=" + filters);
        }
        if (!meta.isEmpty()) {
            out.append(" [").append(String.join("；", meta)).append(']');
        }
        out.append('\n');
    }

    private static void appendDimension(
            StringBuilder out,
            Dimension d,
            List<String> samples,
            String fallbackNote,
            boolean freeText) {
        out.append("    - ").append(d.key()).append("：").append(d.name());
        if (!d.synonyms().isEmpty()) {
            out.append("（").append(String.join("、", d.synonyms())).append("）");
        }
        if (freeText) {
            out.append(" [自由文本备注列，除非问题明确查备注否则不要作为筛选列]");
        } else {
            if (!samples.isEmpty()) {
                out.append("，取值：").append(String.join("、", samples));
            }
            if (!fallbackNote.isBlank()) {
                out.append("（").append(fallbackNote).append("）");
            }
        }
        out.append('\n');
    }

    private static void appendSharedDimensions(
            StringBuilder out,
            List<Dataset> datasets,
            Map<String, List<Metric>> metricsByDataset,
            RenderEnv env) {
        var model = env.model();
        var visibleDimensions = env.visibleDimensions();
        Map<String, List<Dataset>> byDim = new LinkedHashMap<>();
        for (Dataset ds : datasets) {
            boolean hasAdditiveSum =
                    metricsByDataset.getOrDefault(ds.key(), List.of()).stream()
                            .anyMatch(m -> isCrossFactEligibleMetric(model, ds, m));
            if (!hasAdditiveSum) {
                continue;
            }
            for (DatasetField field : ds.fields()) {
                String dimKey = field.dimension();
                if (dimKey == null
                        || !visibleDimensions.containsKey(dimKey)
                        || field.sensitivity() > env.scope().clearance()
                        || field.sensitivity() >= SENSITIVE_LEVEL
                        || isFreeTextNote(dimKey, visibleDimensions.get(dimKey).name())) {
                    continue;
                }
                long count = ds.fields().stream().filter(f -> dimKey.equals(f.dimension())).count();
                if (count == 1) {
                    byDim.computeIfAbsent(dimKey, k -> new ArrayList<>()).add(ds);
                }
            }
        }
        List<String> lines = new ArrayList<>();
        byDim.forEach((dimKey, dsList) -> {
            if (dsList.size() < 2) {
                return;
            }
            // 按 dataSource + domain + field.dataType 分组，确保真正满足跨事实对齐约束。
            Map<String, List<Dataset>> compatible = new LinkedHashMap<>();
            for (Dataset ds : dsList) {
                var field = ds.fieldForDimension(dimKey).orElse(null);
                if (field == null) {
                    continue;
                }
                String sig =
                        ds.dataSource()
                                + "|"
                                + ds.domain()
                                + "|"
                                + Objects.toString(field.dataType(), "");
                compatible.computeIfAbsent(sig, k -> new ArrayList<>()).add(ds);
            }
            for (List<Dataset> group : compatible.values()) {
                if (group.size() >= 2) {
                    Dimension dim = visibleDimensions.get(dimKey);
                    String joined =
                            group.stream()
                                    .map(d -> d.name() + "(" + d.key() + ")")
                                    .collect(Collectors.joining("、"));
                    lines.add(
                            "- "
                                    + dimKey
                                    + "（"
                                    + (dim == null ? dimKey : dim.name())
                                    + "）关联数据集："
                                    + joined);
                }
            }
        });
        if (!lines.isEmpty()) {
            out.append("\n跨事实共享维度（不同数据集的可加求和指标可按以下共享维度并排查询，缺侧自动保留留空）：\n");
            for (String line : lines) {
                out.append(line).append('\n');
            }
        }
    }

    static boolean isCrossFactEligibleMetric(SemanticModel model, Dataset ds, Metric metric) {
        if (ds.customSql()
                || ds.family() != null
                || Objects.toString(ds.timeField(), "").isBlank()
                || "percent".equals(metric.format())) {
            return false;
        }
        MetricCaliber c = defaultCaliber(model, metric);
        var agg = c == null ? null : c.aggregation();
        if (c == null || agg == null) {
            return false;
        }
        return agg.fn() == AggFunction.SUM
                && c.additivity() == Additivity.ADDITIVE
                && ds.key().equals(c.dataset())
                && Objects.equals(c.timeField(), ds.timeField())
                && c.filters().isEmpty();
    }

    private static List<String> sampleValues(
            Dimension dim,
            Dataset ds,
            SemanticModel model,
            Scope scope,
            QueryService queries,
            long deadlineNanos) {
        if (System.nanoTime() > deadlineNanos) {
            return List.of();
        }
        try {
            var candidates =
                    dim.values().stream()
                            .map(Dimension.DimensionValue::value)
                            .limit(MAX_CARDINALITY_FOR_PROMPT)
                            .toList();
            var fetched = queries.values(dim.key(), ds, model, scope, candidates).orElse(null);
            if (fetched == null
                    || !fetched.complete()
                    || fetched.values().isEmpty()
                    || fetched.values().size() > MAX_CARDINALITY_FOR_PROMPT) {
                return List.of();
            }
            return fetched.values().stream()
                    .filter(v -> candidates.isEmpty() || candidates.contains(v))
                    .limit(MAX_LIVE_VALUES_SHOWN)
                    .toList();
        } catch (RuntimeException ignored) {
            return List.of();
        }
    }

    private static List<Dataset> selectDatasets(
            String question,
            SemanticModel model,
            Scope scope,
            Map<String, Metric> queryableMetrics,
            ContextRecallBridge recallBridge,
            @Nullable QuestionFrame previous) {
        List<Dataset> visible =
                model.datasets().stream()
                        .filter(ds -> SemanticSearch.visible(model, ds.domain(), scope))
                        .sorted(Comparator.comparing(Dataset::key))
                        .toList();
        if (queryableMetrics.size() <= FULL_CATALOG_METRIC_LIMIT) {
            return visible;
        }
        Set<String> pinned = new LinkedHashSet<>();
        if (previous != null) {
            for (String mKey : previous.metrics()) {
                pinned.addAll(model.datasetsOf(mKey));
            }
        }
        SemanticSearch search = new SemanticSearch();
        for (var hit : search.mentions(model, question, scope)) {
            if (hit.kind() == SemanticSearch.Kind.METRIC) {
                pinned.addAll(model.datasetsOf(hit.key()));
            }
        }
        for (String rec : recallBridge.recommendMetrics(model, scope, question)) {
            pinned.addAll(model.datasetsOf(rec));
        }
        for (String rec : recallBridge.multilingual(model, scope, question)) {
            pinned.addAll(model.datasetsOf(rec));
        }
        String normQ = question.toLowerCase(Locale.ROOT);
        List<Dataset> scored = new ArrayList<>(visible);
        scored.sort(
                Comparator.<Dataset>comparingInt(ds -> pinned.contains(ds.key()) ? 1 : 0)
                        .reversed()
                        .thenComparing(
                                Comparator.<Dataset>comparingDouble(ds ->
                                                datasetScore(normQ, ds, queryableMetrics, model))
                                        .reversed())
                        .thenComparing(Dataset::key));
        return scored.stream().limit(MAX_DATASETS_WHEN_LARGE).toList();
    }

    private static double datasetScore(
            String normQ, Dataset ds, Map<String, Metric> queryableMetrics, SemanticModel model) {
        Set<String> qTokens = tokens(normQ);
        if (qTokens.isEmpty()) {
            return 0.0;
        }
        StringBuilder corpus = new StringBuilder();
        corpus.append(ds.name()).append(' ').append(ds.key().replace('_', ' ')).append(' ');
        for (Metric m : queryableMetrics.values()) {
            if (model.datasetsOf(m.key()).contains(ds.key())) {
                corpus.append(m.name())
                        .append(' ')
                        .append(String.join(" ", m.synonyms()))
                        .append(' ');
            }
        }
        for (DatasetField f : ds.fields()) {
            if (f.dimension() != null) {
                model.dimension(f.dimension())
                        .ifPresent(d ->
                                corpus.append(d.name())
                                        .append(' ')
                                        .append(String.join(" ", d.synonyms()))
                                        .append(' '));
            }
        }
        Set<String> dTokens = tokens(corpus.toString().toLowerCase(Locale.ROOT));
        long overlap = qTokens.stream().filter(dTokens::contains).count();
        return (double) overlap / qTokens.size();
    }

    private static Set<String> tokens(String text) {
        Set<String> out = new LinkedHashSet<>();
        StringBuilder latin = new StringBuilder();
        StringBuilder han = new StringBuilder();
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (Character.isLetterOrDigit(c) && c < 128) {
                latin.append(Character.toLowerCase(c));
                flushHan(han, out);
            } else if (Character.UnicodeScript.of(c) == Character.UnicodeScript.HAN) {
                han.append(c);
                flushLatin(latin, out);
            } else {
                flushLatin(latin, out);
                flushHan(han, out);
            }
        }
        flushLatin(latin, out);
        flushHan(han, out);
        return out;
    }

    private static void flushLatin(StringBuilder sb, Set<String> out) {
        if (sb.length() >= 2) {
            out.add(sb.toString());
        }
        sb.setLength(0);
    }

    private static void flushHan(StringBuilder sb, Set<String> out) {
        if (sb.length() >= 2) {
            for (int i = 0; i < sb.length() - 1; i++) {
                out.add(sb.substring(i, i + 2));
            }
        }
        sb.setLength(0);
    }

    private static String metricUnitForField(
            List<Metric> dsMetrics, SemanticModel model, String fieldKey) {
        for (Metric m : dsMetrics) {
            MetricCaliber c = defaultCaliber(model, m);
            var agg = c == null ? null : c.aggregation();
            if (agg != null
                    && fieldKey.equals(agg.field())
                    && m.unit() != null
                    && !m.unit().isBlank()) {
                return m.unit();
            }
        }
        return "";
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

    private static Set<String> sensitiveDimensions(SemanticModel model) {
        Set<String> sensitive = new LinkedHashSet<>();
        for (Dataset ds : model.datasets()) {
            for (DatasetField field : ds.fields()) {
                if (field.dimension() != null && field.sensitivity() >= SENSITIVE_LEVEL) {
                    sensitive.add(field.dimension());
                }
            }
        }
        return sensitive;
    }

    static @Nullable MetricCaliber defaultCaliber(SemanticModel model, Metric metric) {
        if (metric.defaultCaliber() == null) {
            return null;
        }
        return model.caliber(metric.defaultCaliber()).orElse(null);
    }

    private static String summarizeFilters(RenderEnv env, @Nullable MetricCaliber caliber) {
        if (caliber == null || caliber.filters().isEmpty()) {
            return "";
        }
        var source = env.model().dataset(caliber.dataset()).orElse(null);
        if (source == null || !env.unrestricted().contains(source.key())) {
            return "已应用";
        }
        List<String> parts = new ArrayList<>();
        for (FieldFilter f : caliber.filters()) {
            var field = source.field(f.field()).orElse(null);
            if (field == null
                    || field.sensitivity() >= SENSITIVE_LEVEL
                    || field.sensitivity() > env.scope().clearance()
                    || field.calculated()
                    || field.dimension() == null) {
                return "已应用";
            }
            var dim = env.visibleDimensions().get(field.dimension());
            if (dim == null
                    || env.sensitiveDims().contains(dim.key())
                    || isFreeTextNote(dim.key(), dim.name())) {
                return "已应用";
            }
            parts.add(dim.name() + " " + f.op() + " " + f.values());
        }
        return String.join("，", parts);
    }
}
