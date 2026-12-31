package io.staffos.app.intelligence;

import io.staffos.app.store.LogicalViewService;
import io.staffos.app.store.LogicalViewService.LogicalViewRequest;
import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.common.Scope;
import io.staffos.metrics.MetricService;
import io.staffos.metrics.SemanticDeduplicator;
import io.staffos.metrics.SemanticDeduplicator.CheckRequest;
import io.staffos.metrics.SemanticDeduplicator.DuplicateMatch;
import io.staffos.modeling.yaml.SemanticYamlBundle;
import io.staffos.modeling.yaml.SemanticYamlCodec;
import io.staffos.modeling.yaml.SemanticYamlCodec.ValidationResult;
import io.staffos.semantic.model.Aggregation;
import io.staffos.semantic.model.Dataset;
import io.staffos.semantic.model.Dataset.DatasetField;
import io.staffos.semantic.model.Dimension;
import io.staffos.semantic.model.Domain;
import io.staffos.semantic.model.Enums.AggFunction;
import io.staffos.semantic.model.Enums.SemanticType;
import io.staffos.semantic.model.Metric;
import io.staffos.semantic.model.OntologyAsset;
import io.staffos.semantic.model.SemanticModel;
import io.staffos.semantic.service.SemanticRepository;
import io.staffos.semantic.service.SemanticSearch;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;

/** 统一语义工作台总览与 AI 建模草稿编排（纯元数据与只读分析，不自动发布、不读取业务行）。 */
@Service
public class SemanticWorkbenchService {
    private static final int MAX_DRAFT_METRICS = 8;
    private static final Set<String> SOFT_DELETE_HINTS =
            Set.of("status", "state", "is_deleted", "deleted", "is_active", "active", "valid");

    private final SemanticRepository semantics;
    private final MetricService metrics;
    private final LogicalViewService logicalViews;

    public SemanticWorkbenchService(
            SemanticRepository semantics, MetricService metrics, LogicalViewService logicalViews) {
        this.semantics = semantics;
        this.metrics = metrics;
        this.logicalViews = logicalViews;
    }

    public record WorkbenchSummary(
            int domainCount,
            int datasetCount,
            int metricCount,
            int dimensionCount,
            int logicalViewCount,
            int ontologyObjectCount,
            int ontologyRelationCount,
            int pendingReviewCount) {}

    public record YamlExportResponse(long version, String schemaVersion, String yaml) {}

    public record YamlImportResponse(
            boolean valid,
            int logicalViewsApplied,
            List<SemanticYamlCodec.DiffEntry> pendingGovernanceDiffs,
            List<SemanticYamlCodec.MetricDuplicateReport> duplicates,
            List<String> notices) {}

    public record DomainCard(
            String key,
            String name,
            int datasetCount,
            int metricCount,
            int dimensionCount,
            int ontologyObjectCount,
            int ontologyRelationCount,
            List<String> sampleMetrics) {}

    public record WorkbenchView(long version, WorkbenchSummary summary, List<DomainCard> domains) {}

    public record AiDraftRequest(
            String prompt, @Nullable List<String> datasetKeys, @Nullable String domain) {
        public AiDraftRequest {
            prompt = prompt == null ? "" : prompt.strip();
            datasetKeys = datasetKeys == null ? List.of() : List.copyOf(datasetKeys);
        }
    }

    public record MatchedDataset(
            String key,
            String name,
            String domain,
            String baseTable,
            int fieldCount,
            int baseFilterCount) {}

    public record SuggestedMetric(
            String datasetKey,
            String datasetName,
            String suggestedKey,
            String suggestedName,
            String fieldKey,
            AggFunction function,
            String timeField,
            List<DuplicateMatch> duplicates) {}

    public record SuggestedBaseFilter(
            String datasetKey,
            String datasetName,
            String fieldKey,
            String fieldName,
            String recommendedOp,
            String rationale) {}

    public record AiDraftResponse(
            List<MatchedDataset> matchedDatasets,
            List<SuggestedMetric> suggestedMetrics,
            List<SuggestedBaseFilter> suggestedBaseFilters,
            List<String> notices) {}

    public WorkbenchView workbench(Scope scope) {
        SemanticModel m = semantics.current(scope);
        List<Domain> visibleDomains =
                m.domains().stream()
                        .filter(d -> SemanticSearch.visible(m, d.key(), scope))
                        .sorted(Comparator.comparing(Domain::key))
                        .toList();

        List<Dataset> visibleDatasets =
                m.datasets().stream()
                        .filter(ds -> !ds.questionFile())
                        .filter(ds -> SemanticSearch.visible(m, ds.domain(), scope))
                        .toList();
        List<Metric> visibleMetrics =
                m.metrics().stream().filter(x -> SemanticSearch.queryable(m, x, scope)).toList();
        List<Dimension> visibleDims =
                m.dimensions().stream()
                        .filter(x -> SemanticSearch.visible(m, x.domain(), scope))
                        .toList();
        List<OntologyAsset> visibleOntology =
                m.ontologyAssets().stream()
                        .filter(a -> SemanticSearch.visible(m, a.domain(), scope))
                        .toList();

        Map<String, List<Dataset>> dsByDomain =
                visibleDatasets.stream().collect(Collectors.groupingBy(Dataset::domain));
        Map<String, List<Metric>> mByDomain =
                visibleMetrics.stream().collect(Collectors.groupingBy(Metric::domain));
        Map<String, List<Dimension>> dimByDomain =
                visibleDims.stream().collect(Collectors.groupingBy(Dimension::domain));
        Map<String, List<OntologyAsset>> ontByDomain =
                visibleOntology.stream().collect(Collectors.groupingBy(OntologyAsset::domain));

        List<DomainCard> cards = new ArrayList<>();
        for (Domain d : visibleDomains) {
            List<Metric> dm = mByDomain.getOrDefault(d.key(), List.of());
            List<OntologyAsset> ont = ontByDomain.getOrDefault(d.key(), List.of());
            int objects =
                    (int)
                            ont.stream()
                                    .filter(a ->
                                            a.kind() == OntologyAsset.Kind.OBJECT
                                                    || a.kind() == OntologyAsset.Kind.EVENT)
                                    .count();
            int relations =
                    (int) ont.stream().filter(a -> a.kind() == OntologyAsset.Kind.RELATION).count();
            cards.add(
                    new DomainCard(
                            d.key(),
                            d.name(),
                            dsByDomain.getOrDefault(d.key(), List.of()).size(),
                            dm.size(),
                            dimByDomain.getOrDefault(d.key(), List.of()).size(),
                            objects,
                            relations,
                            dm.stream().limit(4).map(Metric::name).toList()));
        }

        int totalObjects =
                (int)
                        visibleOntology.stream()
                                .filter(a ->
                                        a.kind() == OntologyAsset.Kind.OBJECT
                                                || a.kind() == OntologyAsset.Kind.EVENT)
                                .count();
        int totalRelations =
                (int)
                        visibleOntology.stream()
                                .filter(a -> a.kind() == OntologyAsset.Kind.RELATION)
                                .count();
        boolean steward = scope.roles().contains("data_steward") || scope.roles().contains("admin");
        int pendingReviews = steward ? metrics.read().reviews(scope).size() : 0;

        int logicalViewCount =
                (int)
                        m.logicalViews().stream()
                                .filter(v -> SemanticSearch.visible(m, v.domain(), scope))
                                .count();
        WorkbenchSummary summary =
                new WorkbenchSummary(
                        visibleDomains.size(),
                        visibleDatasets.size(),
                        visibleMetrics.size(),
                        visibleDims.size(),
                        logicalViewCount,
                        totalObjects,
                        totalRelations,
                        pendingReviews);
        return new WorkbenchView(m.version(), summary, List.copyOf(cards));
    }

    public YamlExportResponse exportYaml(
            Scope scope, @Nullable String domain, @Nullable String dataset) {
        SemanticModel m = semantics.current(scope);
        String yaml = SemanticYamlCodec.exportYaml(m, scope, domain, dataset);
        return new YamlExportResponse(m.version(), SemanticYamlBundle.VERSION, yaml);
    }

    public ValidationResult validateYaml(Scope scope, String yaml) {
        return SemanticYamlCodec.validateYaml(yaml, semantics.current(scope), scope);
    }

    /** 按拓扑序导入逻辑视图，其余数据集/指标/本体变更以待治理草稿清单返回（绝不绕过审批直发）。 */
    public YamlImportResponse importYaml(Scope scope, String yaml) {
        SemanticModel current = semantics.current(scope);
        ValidationResult res = SemanticYamlCodec.validateYaml(yaml, current, scope);
        var parsed = res.parsed();
        if (!res.valid() || parsed == null) {
            throw new BiException(
                    ErrorCode.INVALID_QUERY,
                    "YAML 校验未通过："
                            + res.issues().stream()
                                    .map(i -> i.key() + ": " + i.message())
                                    .collect(Collectors.joining("；")));
        }
        List<LogicalViewRequest> viewReqs =
                parsed.logicalViews().stream()
                        .map(v -> {
                            String sql = v.sql();
                            return new LogicalViewRequest(
                                    v.key(),
                                    v.name(),
                                    v.description(),
                                    v.domain(),
                                    v.dataSource(),
                                    sql == null ? "" : sql,
                                    v.columns(),
                                    null);
                        })
                        .toList();
        int appliedViews = logicalViews.applyBatch(scope, viewReqs);
        List<SemanticYamlCodec.DiffEntry> pending =
                res.diffs().stream().filter(d -> !"logicalView".equals(d.kind())).toList();
        List<String> notices = new ArrayList<>();
        if (appliedViews > 0) {
            notices.add("已按拓扑序同步 " + appliedViews + " 个逻辑视图至当前租户目录。");
        }
        if (!pending.isEmpty()) {
            notices.add("检测到 " + pending.size() + " 项数据集/指标/本体变更，已纳入待治理草稿清单，请按既有草稿与双人审批流程发布。");
        }
        return new YamlImportResponse(true, appliedViews, pending, res.duplicates(), notices);
    }

    public AiDraftResponse aiDraft(Scope scope, AiDraftRequest req) {
        SemanticModel m = semantics.current(scope);
        String filterDomain = req.domain();
        List<Dataset> visibleDatasets =
                m.datasets().stream()
                        .filter(ds -> !ds.questionFile())
                        .filter(ds -> SemanticSearch.visible(m, ds.domain(), scope))
                        .filter(ds ->
                                filterDomain == null
                                        || filterDomain.isBlank()
                                        || filterDomain.equals(ds.domain()))
                        .sorted(Comparator.comparing(Dataset::key))
                        .toList();

        List<Dataset> matched = selectDatasets(visibleDatasets, req);
        List<MatchedDataset> matchedViews =
                matched.stream()
                        .map(ds ->
                                new MatchedDataset(
                                        ds.key(),
                                        ds.name(),
                                        ds.domain(),
                                        ds.baseLabel(),
                                        ds.fields().size(),
                                        ds.baseFilters().size()))
                        .toList();

        List<SuggestedMetric> suggestedMetrics = new ArrayList<>();
        List<SuggestedBaseFilter> suggestedFilters = new ArrayList<>();
        Map<String, Boolean> seenKeys = new LinkedHashMap<>();

        for (Dataset ds : matched) {
            for (DatasetField f : ds.fields()) {
                if (f.semanticType() == SemanticType.MEASURE
                        && suggestedMetrics.size() < MAX_DRAFT_METRICS) {
                    String sugKey = (ds.key() + "_" + f.key()).toLowerCase(Locale.ROOT);
                    if (seenKeys.putIfAbsent(sugKey, Boolean.TRUE) != null) {
                        continue;
                    }
                    String sugName = (f.description().isBlank() ? f.key() : f.description()) + "汇总";
                    Aggregation agg = new Aggregation(AggFunction.SUM, f.key());
                    List<DuplicateMatch> dups =
                            SemanticDeduplicator.check(
                                    m,
                                    scope,
                                    new CheckRequest(
                                            null,
                                            sugName,
                                            List.of(f.description()),
                                            ds.key(),
                                            agg,
                                            null,
                                            null,
                                            List.of(),
                                            ds.timeField(),
                                            null));
                    suggestedMetrics.add(
                            new SuggestedMetric(
                                    ds.key(),
                                    ds.name(),
                                    sugKey,
                                    sugName,
                                    f.key(),
                                    AggFunction.SUM,
                                    ds.timeField(),
                                    dups));
                }
                if (!f.calculated()
                        && ds.baseAlias().equals(f.alias())
                        && looksLikeStatusOrSoftDelete(f)
                        && ds.baseFilters().stream().noneMatch(bf -> bf.field().equals(f.key()))) {
                    suggestedFilters.add(
                            new SuggestedBaseFilter(
                                    ds.key(),
                                    ds.name(),
                                    f.key(),
                                    f.description().isBlank() ? f.key() : f.description(),
                                    "ne",
                                    "疑似状态/逻辑删除列，建议在数据集默认过滤中统一排除无效记录，避免各指标重复配置"));
                }
            }
        }

        List<String> notices = new ArrayList<>();
        if (matched.isEmpty()) {
            notices.add("未匹配到可见数据集，请指定数据集范围或先在「数据集」中接入物理表。");
        } else {
            notices.add("以上为只读建模草案，不会自动发布；请按提示复用已有指标，或进入数据集/指标草稿评审流程。");
        }
        return new AiDraftResponse(
                matchedViews,
                List.copyOf(suggestedMetrics),
                List.copyOf(suggestedFilters),
                List.copyOf(notices));
    }

    private static List<Dataset> selectDatasets(List<Dataset> visible, AiDraftRequest req) {
        List<String> keys = req.datasetKeys();
        if (keys != null && !keys.isEmpty()) {
            Set<String> wanted = Set.copyOf(keys);
            return visible.stream().filter(ds -> wanted.contains(ds.key())).toList();
        }
        String p = req.prompt().toLowerCase(Locale.ROOT);
        if (p.isEmpty()) {
            return visible.stream().limit(3).toList();
        }
        List<Dataset> hits =
                visible.stream()
                        .filter(ds ->
                                p.contains(ds.key().toLowerCase(Locale.ROOT))
                                        || p.contains(ds.name().toLowerCase(Locale.ROOT))
                                        || p.contains(ds.domain().toLowerCase(Locale.ROOT))
                                        || ds.fields().stream()
                                                .anyMatch(f ->
                                                        !f.description().isBlank()
                                                                && p.contains(
                                                                        f.description()
                                                                                .toLowerCase(
                                                                                        Locale
                                                                                                .ROOT))))
                        .limit(5)
                        .toList();
        return hits.isEmpty() ? visible.stream().limit(3).toList() : hits;
    }

    private static boolean looksLikeStatusOrSoftDelete(DatasetField f) {
        String k = f.key().toLowerCase(Locale.ROOT);
        for (String h : SOFT_DELETE_HINTS) {
            if (k.equals(h) || k.endsWith("_" + h)) {
                return true;
            }
        }
        return false;
    }
}
