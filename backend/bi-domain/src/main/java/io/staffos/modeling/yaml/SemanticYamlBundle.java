package io.staffos.modeling.yaml;

import io.staffos.semantic.model.Aggregation;
import io.staffos.semantic.model.ConversionSpec;
import io.staffos.semantic.model.FieldFilter;
import io.staffos.semantic.model.LogicalView.ViewColumn;
import io.staffos.semantic.model.NonAdditiveSpec;
import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * 声明式语义包（{@code semantic-bundle/v1}）YAML 模型。
 *
 * <p>单文件可同时声明五类语义资产，校验与导入始终按固定拓扑序执行： {@code logicalViews → datasets → dimensions → metrics → ontology}，
 * 与书写顺序无关；导入操作一律进入草稿/待评审治理流，绝不绕过审批直发。
 */
public record SemanticYamlBundle(
        String version,
        List<LogicalViewEntry> logicalViews,
        List<DatasetEntry> datasets,
        List<DimensionEntry> dimensions,
        List<MetricEntry> metrics,
        List<OntologyEntry> ontology) {
    public static final String VERSION = "semantic-bundle/v1";

    public SemanticYamlBundle {
        version = version == null || version.isBlank() ? VERSION : version.strip();
        logicalViews = logicalViews == null ? List.of() : List.copyOf(logicalViews);
        datasets = datasets == null ? List.of() : List.copyOf(datasets);
        dimensions = dimensions == null ? List.of() : List.copyOf(dimensions);
        metrics = metrics == null ? List.of() : List.copyOf(metrics);
        ontology = ontology == null ? List.of() : List.copyOf(ontology);
    }

    public record LogicalViewEntry(
            String key,
            String name,
            @Nullable String description,
            String domain,
            String dataSource,
            @Nullable String sql,
            List<ViewColumn> columns) {
        public LogicalViewEntry {
            columns = columns == null ? List.of() : List.copyOf(columns);
        }
    }

    public record JoinEntry(
            String table,
            String alias,
            String on,
            String cardinality,
            String type,
            List<FieldFilter> filters) {
        public JoinEntry {
            filters = filters == null ? List.of() : List.copyOf(filters);
        }
    }

    public record DatasetEntry(
            String key,
            String name,
            String domain,
            String dataSource,
            String baseTable,
            String baseAlias,
            String timeField,
            @Nullable String baseSql,
            List<FieldFilter> baseFilters,
            List<JoinEntry> joins) {
        public DatasetEntry {
            baseFilters = baseFilters == null ? List.of() : List.copyOf(baseFilters);
            joins = joins == null ? List.of() : List.copyOf(joins);
        }
    }

    public record DimensionEntry(
            String key,
            String name,
            String domain,
            String type,
            @Nullable String parent,
            List<String> synonyms) {
        public DimensionEntry {
            synonyms = synonyms == null ? List.of() : List.copyOf(synonyms);
        }
    }

    public record MetricEntry(
            String key,
            String name,
            String domain,
            @Nullable String dataset,
            @Nullable Aggregation aggregation,
            @Nullable Aggregation numerator,
            @Nullable Aggregation denominator,
            List<FieldFilter> filters,
            @Nullable String timeField,
            @Nullable String additivity,
            @Nullable String expression,
            @Nullable NonAdditiveSpec nonAdditive,
            @Nullable ConversionSpec conversion,
            @Nullable String unit,
            @Nullable String format,
            @Nullable String description,
            List<String> synonyms) {
        public MetricEntry {
            filters = filters == null ? List.of() : List.copyOf(filters);
            synonyms = synonyms == null ? List.of() : List.copyOf(synonyms);
        }
    }

    public record OntologyEntry(
            String id,
            String kind,
            String key,
            String label,
            String domain,
            @Nullable String dataset,
            List<String> identityFields) {
        public OntologyEntry {
            identityFields = identityFields == null ? List.of() : List.copyOf(identityFields);
        }
    }
}
