package io.staffos.modeling.yaml;

import io.staffos.common.Scope;
import io.staffos.metrics.SemanticDeduplicator;
import io.staffos.metrics.SemanticDeduplicator.CheckRequest;
import io.staffos.metrics.SemanticDeduplicator.DuplicateMatch;
import io.staffos.modeling.yaml.SemanticYamlBundle.DatasetEntry;
import io.staffos.modeling.yaml.SemanticYamlBundle.DimensionEntry;
import io.staffos.modeling.yaml.SemanticYamlBundle.JoinEntry;
import io.staffos.modeling.yaml.SemanticYamlBundle.LogicalViewEntry;
import io.staffos.modeling.yaml.SemanticYamlBundle.MetricEntry;
import io.staffos.modeling.yaml.SemanticYamlBundle.OntologyEntry;
import io.staffos.semantic.model.Dataset;
import io.staffos.semantic.model.Dimension;
import io.staffos.semantic.model.LogicalView;
import io.staffos.semantic.model.Metric;
import io.staffos.semantic.model.MetricCaliber;
import io.staffos.semantic.model.OntologyAsset;
import io.staffos.semantic.model.SemanticModel;
import io.staffos.semantic.service.SemanticSearch;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import tools.jackson.dataformat.yaml.YAMLMapper;

/** 声明式语义包（{@code semantic-bundle/v1}）的导出、拓扑校验、Diff 预览与防重检测。 */
public final class SemanticYamlCodec {
    public static final List<String> TOPOLOGICAL_ORDER =
            List.of("logicalViews", "datasets", "dimensions", "metrics", "ontology");

    private static final Pattern SAFE_KEY = Pattern.compile("[A-Za-z_][A-Za-z0-9_]{0,99}");
    private static final YAMLMapper YAML = YAMLMapper.builder().build();

    private SemanticYamlCodec() {}

    public enum DiffAction {
        CREATE,
        UPDATE,
        UNCHANGED
    }

    public record ValidationIssue(String kind, String key, String level, String message) {}

    public record DiffEntry(String kind, String key, DiffAction action, String summary) {}

    public record MetricDuplicateReport(String metricKey, List<DuplicateMatch> matches) {
        public MetricDuplicateReport {
            matches = List.copyOf(matches);
        }
    }

    public record ValidationResult(
            boolean valid,
            List<String> topologicalOrder,
            List<ValidationIssue> issues,
            List<DiffEntry> diffs,
            List<MetricDuplicateReport> duplicates,
            @Nullable SemanticYamlBundle parsed) {
        public ValidationResult {
            topologicalOrder = List.copyOf(topologicalOrder);
            issues = List.copyOf(issues);
            diffs = List.copyOf(diffs);
            duplicates = List.copyOf(duplicates);
        }
    }

    /** 按当前租户与用户可见范围导出 YAML；无管理员/数据管理员角色时剥离底层物理 SQL。 */
    public static String exportYaml(
            SemanticModel model,
            Scope scope,
            @Nullable String domainFilter,
            @Nullable String datasetFilter) {
        boolean canSeeSql =
                scope.roles().contains("admin") || scope.roles().contains("data_steward");

        List<LogicalViewEntry> views =
                model.logicalViews().stream()
                        .filter(v -> SemanticSearch.visible(model, v.domain(), scope))
                        .filter(v -> matches(domainFilter, v.domain()))
                        .sorted(Comparator.comparing(LogicalView::key))
                        .map(v ->
                                new LogicalViewEntry(
                                        v.key(),
                                        v.name(),
                                        v.description(),
                                        v.domain(),
                                        v.dataSource(),
                                        canSeeSql ? v.sql() : null,
                                        v.columns()))
                        .toList();

        List<DatasetEntry> datasets =
                model.datasets().stream()
                        .filter(ds -> !ds.questionFile())
                        .filter(ds -> SemanticSearch.visible(model, ds.domain(), scope))
                        .filter(ds -> matches(domainFilter, ds.domain()))
                        .filter(ds -> matches(datasetFilter, ds.key()))
                        .sorted(Comparator.comparing(Dataset::key))
                        .map(ds ->
                                new DatasetEntry(
                                        ds.key(),
                                        ds.name(),
                                        ds.domain(),
                                        ds.dataSource(),
                                        canSeeSql ? ds.baseTable() : "",
                                        canSeeSql ? ds.baseAlias() : "",
                                        ds.timeField(),
                                        canSeeSql ? ds.baseSql() : null,
                                        ds.baseFilters(),
                                        canSeeSql
                                                ? ds.joins().stream()
                                                        .map(j ->
                                                                new JoinEntry(
                                                                        j.table(),
                                                                        j.alias(),
                                                                        j.on(),
                                                                        j.cardinality().name(),
                                                                        j.type().name(),
                                                                        j.filters()))
                                                        .toList()
                                                : List.of()))
                        .toList();

        List<DimensionEntry> dimensions =
                model.dimensions().stream()
                        .filter(d -> SemanticSearch.visible(model, d.domain(), scope))
                        .filter(d -> matches(domainFilter, d.domain()))
                        .sorted(Comparator.comparing(Dimension::key))
                        .map(d ->
                                new DimensionEntry(
                                        d.key(),
                                        d.name(),
                                        d.domain(),
                                        d.type().name(),
                                        d.parent(),
                                        d.synonyms()))
                        .toList();

        List<MetricEntry> metrics =
                model.metrics().stream()
                        .filter(m -> SemanticSearch.queryable(model, m, scope))
                        .filter(m -> matches(domainFilter, m.domain()))
                        .filter(m ->
                                datasetFilter == null
                                        || datasetFilter.isBlank()
                                        || model.datasetsOf(m.key()).contains(datasetFilter))
                        .sorted(Comparator.comparing(Metric::key))
                        .map(m -> toMetricEntry(model, m))
                        .toList();

        List<OntologyEntry> ontology =
                model.ontologyAssets().stream()
                        .filter(a -> SemanticSearch.visible(model, a.domain(), scope))
                        .filter(a -> matches(domainFilter, a.domain()))
                        .sorted(Comparator.comparing(OntologyAsset::id))
                        .map(a ->
                                new OntologyEntry(
                                        a.id(),
                                        a.kind().name(),
                                        a.key(),
                                        a.label(),
                                        a.domain(),
                                        a.dataset(),
                                        a.identityFields()))
                        .toList();

        SemanticYamlBundle bundle =
                new SemanticYamlBundle(
                        SemanticYamlBundle.VERSION, views, datasets, dimensions, metrics, ontology);
        return YAML.writeValueAsString(bundle);
    }

    /** 解析并按固定拓扑序校验 YAML 语义包，返回问题清单、Diff 预览与指标防重检测结果。 */
    public static ValidationResult validateYaml(
            String yamlText, SemanticModel current, Scope scope) {
        if (yamlText == null || yamlText.isBlank()) {
            return new ValidationResult(
                    false,
                    TOPOLOGICAL_ORDER,
                    List.of(new ValidationIssue("bundle", "yaml", "ERROR", "YAML 内容不能为空")),
                    List.of(),
                    List.of(),
                    null);
        }
        SemanticYamlBundle bundle;
        try {
            bundle = YAML.readValue(yamlText, SemanticYamlBundle.class);
        } catch (RuntimeException e) {
            return new ValidationResult(
                    false,
                    TOPOLOGICAL_ORDER,
                    List.of(
                            new ValidationIssue(
                                    "bundle", "yaml", "ERROR", "YAML 语法解析失败：" + e.getMessage())),
                    List.of(),
                    List.of(),
                    null);
        }

        List<ValidationIssue> issues = new ArrayList<>();
        List<DiffEntry> diffs = new ArrayList<>();
        List<MetricDuplicateReport> dupReports = new ArrayList<>();

        if (!SemanticYamlBundle.VERSION.equals(bundle.version())) {
            issues.add(
                    new ValidationIssue(
                            "bundle",
                            "version",
                            "ERROR",
                            "不支持的配置版本 " + bundle.version() + "，请使用 " + SemanticYamlBundle.VERSION));
        }

        // 1. logicalViews → 2. datasets → 3. dimensions → 4. metrics → 5. ontology
        validateLogicalViews(bundle.logicalViews(), current, issues, diffs);
        Set<String> datasetKeys = validateDatasets(bundle.datasets(), current, issues, diffs);
        validateDimensions(bundle.dimensions(), current, issues, diffs);
        validateMetrics(bundle.metrics(), current, scope, datasetKeys, issues, diffs, dupReports);
        validateOntology(bundle.ontology(), current, issues, diffs);

        boolean valid = issues.stream().noneMatch(i -> "ERROR".equals(i.level()));
        return new ValidationResult(valid, TOPOLOGICAL_ORDER, issues, diffs, dupReports, bundle);
    }

    private static void validateLogicalViews(
            List<LogicalViewEntry> views,
            SemanticModel current,
            List<ValidationIssue> issues,
            List<DiffEntry> diffs) {
        Set<String> seen = new HashSet<>();
        for (LogicalViewEntry v : views) {
            checkKey("logicalView", v.key(), seen, issues);
            checkDomain("logicalView", v.key(), v.domain(), current, issues);
            String viewSql = v.sql();
            if (viewSql == null || viewSql.isBlank()) {
                issues.add(new ValidationIssue("logicalView", v.key(), "ERROR", "逻辑视图缺少 SQL 定义"));
            } else {
                String upper = viewSql.strip().toUpperCase(Locale.ROOT);
                if (!upper.startsWith("SELECT") && !upper.startsWith("WITH")) {
                    issues.add(
                            new ValidationIssue(
                                    "logicalView",
                                    v.key(),
                                    "ERROR",
                                    "逻辑视图 SQL 必须以 SELECT 或 WITH 开头"));
                }
            }
            if (v.columns().isEmpty()) {
                issues.add(
                        new ValidationIssue("logicalView", v.key(), "ERROR", "逻辑视图至少需要声明 1 列输出字段"));
            }
            boolean exists = current.logicalView(v.key()).isPresent();
            diffs.add(
                    new DiffEntry(
                            "logicalView",
                            v.key(),
                            exists ? DiffAction.UPDATE : DiffAction.CREATE,
                            (exists ? "更新逻辑视图 " : "新建逻辑视图 ") + v.name()));
        }
    }

    private static Set<String> validateDatasets(
            List<DatasetEntry> datasets,
            SemanticModel current,
            List<ValidationIssue> issues,
            List<DiffEntry> diffs) {
        Set<String> seen = new HashSet<>();
        for (DatasetEntry ds : datasets) {
            checkKey("dataset", ds.key(), seen, issues);
            checkDomain("dataset", ds.key(), ds.domain(), current, issues);
            boolean exists = current.dataset(ds.key()).isPresent();
            diffs.add(
                    new DiffEntry(
                            "dataset",
                            ds.key(),
                            exists ? DiffAction.UPDATE : DiffAction.CREATE,
                            (exists ? "生成数据集草稿更新 " : "生成新数据集草稿 ") + ds.name()));
        }
        return seen;
    }

    private static void validateDimensions(
            List<DimensionEntry> dims,
            SemanticModel current,
            List<ValidationIssue> issues,
            List<DiffEntry> diffs) {
        Set<String> seen = new HashSet<>();
        for (DimensionEntry d : dims) {
            checkKey("dimension", d.key(), seen, issues);
            checkDomain("dimension", d.key(), d.domain(), current, issues);
            boolean exists = current.dimension(d.key()).isPresent();
            diffs.add(
                    new DiffEntry(
                            "dimension",
                            d.key(),
                            exists ? DiffAction.UPDATE : DiffAction.CREATE,
                            (exists ? "更新维度 " : "新建维度 ") + d.name()));
        }
    }

    private static void validateMetrics(
            List<MetricEntry> metrics,
            SemanticModel current,
            Scope scope,
            Set<String> datasetKeys,
            List<ValidationIssue> issues,
            List<DiffEntry> diffs,
            List<MetricDuplicateReport> dupReports) {
        Set<String> seen = new HashSet<>();
        for (MetricEntry m : metrics) {
            checkKey("metric", m.key(), seen, issues);
            checkDomain("metric", m.key(), m.domain(), current, issues);
            String metricExpr = m.expression();
            String metricDataset = m.dataset();
            if ((metricExpr == null || metricExpr.isBlank())
                    && m.conversion() == null
                    && (metricDataset == null
                            || (!datasetKeys.contains(metricDataset)
                                    && current.dataset(metricDataset).isEmpty()))) {
                issues.add(
                        new ValidationIssue(
                                "metric",
                                m.key(),
                                "ERROR",
                                "原子指标引用的数据集 " + metricDataset + " 不存在于当前空间或本 YAML 文件中"));
            }
            boolean exists = current.metric(m.key()).isPresent();
            diffs.add(
                    new DiffEntry(
                            "metric",
                            m.key(),
                            exists ? DiffAction.UPDATE : DiffAction.CREATE,
                            (exists ? "提交指标口径变更评审 " : "新建待评审指标 ") + m.name()));
            List<DuplicateMatch> dups =
                    SemanticDeduplicator.check(
                            current,
                            scope,
                            new CheckRequest(
                                    exists ? m.key() : null,
                                    m.name(),
                                    m.synonyms(),
                                    m.dataset(),
                                    m.aggregation(),
                                    m.numerator(),
                                    m.denominator(),
                                    m.filters(),
                                    m.timeField(),
                                    m.expression()));
            if (!dups.isEmpty()) {
                dupReports.add(new MetricDuplicateReport(m.key(), dups));
            }
        }
    }

    private static void validateOntology(
            List<OntologyEntry> ontology,
            SemanticModel current,
            List<ValidationIssue> issues,
            List<DiffEntry> diffs) {
        Set<String> seen = new HashSet<>();
        for (OntologyEntry o : ontology) {
            if (o.key() == null || o.key().isBlank()) {
                issues.add(new ValidationIssue("ontology", o.id(), "ERROR", "本体定义缺少 key"));
            }
            if (o.id() != null && !o.id().isBlank() && !seen.add(o.id())) {
                issues.add(
                        new ValidationIssue("ontology", o.id(), "ERROR", "本体定义 ID 重复：" + o.id()));
            }
            checkDomain("ontology", o.key(), o.domain(), current, issues);
            boolean exists = o.id() != null && current.ontologyAsset(o.id()).isPresent();
            diffs.add(
                    new DiffEntry(
                            "ontology",
                            o.key() == null ? o.id() : o.key(),
                            exists ? DiffAction.UPDATE : DiffAction.CREATE,
                            (exists ? "更新本体草稿 " : "新建本体草稿 ") + o.label()));
        }
    }

    private static MetricEntry toMetricEntry(SemanticModel model, Metric m) {
        MetricCaliber c =
                m.defaultCaliber() == null ? null : model.caliber(m.defaultCaliber()).orElse(null);
        return new MetricEntry(
                m.key(),
                m.name(),
                m.domain(),
                c == null ? null : c.dataset(),
                c == null ? null : c.aggregation(),
                c == null ? null : c.numerator(),
                c == null ? null : c.denominator(),
                c == null ? List.of() : c.filters(),
                c == null ? null : c.timeField(),
                c == null ? null : c.additivity().name(),
                c == null ? null : c.expression(),
                c == null ? null : c.nonAdditive(),
                c == null ? null : c.conversion(),
                m.unit(),
                m.format(),
                m.description(),
                m.synonyms());
    }

    private static void checkKey(
            String kind, @Nullable String key, Set<String> seen, List<ValidationIssue> issues) {
        if (key == null || !SAFE_KEY.matcher(key).matches()) {
            issues.add(
                    new ValidationIssue(
                            kind, String.valueOf(key), "ERROR", "标识必须以字母或下划线开头，仅含字母、数字与下划线"));
            return;
        }
        if (!seen.add(key)) {
            issues.add(new ValidationIssue(kind, key, "ERROR", "同一 YAML 中存在重复标识：" + key));
        }
    }

    private static void checkDomain(
            String kind,
            @Nullable String key,
            @Nullable String domain,
            SemanticModel current,
            List<ValidationIssue> issues) {
        if (domain == null || domain.isBlank() || current.domain(domain).isEmpty()) {
            issues.add(
                    new ValidationIssue(kind, String.valueOf(key), "ERROR", "所属业务域不存在：" + domain));
        }
    }

    private static boolean matches(@Nullable String filter, String value) {
        return filter == null || filter.isBlank() || filter.equals(value);
    }
}
