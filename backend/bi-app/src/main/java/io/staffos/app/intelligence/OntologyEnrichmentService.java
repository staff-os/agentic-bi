package io.staffos.app.intelligence;

import io.staffos.app.store.FieldValueProfileStore;
import io.staffos.app.store.RuleProvenanceStore;
import io.staffos.app.store.RuleProvenanceStore.StoredProvenance;
import io.staffos.app.store.SemanticQueryDifferenceStore;
import io.staffos.app.store.SemanticQueryDifferenceStore.PatternId;
import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.common.Scope;
import io.staffos.datasource.DataSourceRecord;
import io.staffos.datasource.DataSourceService;
import io.staffos.datasource.DataSourceType;
import io.staffos.datasource.FieldValueProfile;
import io.staffos.datasource.TableMeta;
import io.staffos.datasource.jdbc.ExtractedSqlRules;
import io.staffos.datasource.jdbc.FallbackValueDetector;
import io.staffos.datasource.jdbc.FieldValueProfiler;
import io.staffos.datasource.jdbc.QueryRuleExtractor;
import io.staffos.datasource.jdbc.RuleValidationGate;
import io.staffos.modeling.DatasetSpec;
import io.staffos.modeling.ModelingService;
import io.staffos.query.protocol.SemanticQuery;
import io.staffos.query.protocol.SemanticQueryDifference;
import io.staffos.query.protocol.SemanticQueryDifference.DifferenceSummary;
import io.staffos.semantic.model.Dataset;
import io.staffos.semantic.model.Dataset.DatasetField;
import io.staffos.semantic.model.RuleProvenance;
import io.staffos.semantic.model.SemanticModel;
import io.staffos.semantic.service.SemanticRepository;
import io.staffos.semantic.service.SemanticSearch;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;
import javax.sql.DataSource;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;

/**
 * Coordinates P1 ontology enrichment capabilities: deterministic SQL rule extraction with
 * three-gate validation, and tenant-isolated sanitized field value profiling.
 */
@Service
public class OntologyEnrichmentService {
    private static final int SENSITIVE_LEVEL = 2;
    private static final int MAX_METRICS = 10;
    private static final int MAX_REVIEWS = 50;

    private final ModelingService modeling;
    private final DataSourceService dataSources;
    private final SemanticRepository semantics;
    private final FieldValueProfileStore profileStore;
    private final RuleProvenanceStore provenanceStore;
    private final SemanticQueryDifferenceStore differenceStore;
    private final Clock clock;

    public OntologyEnrichmentService(
            ModelingService modeling,
            DataSourceService dataSources,
            SemanticRepository semantics,
            FieldValueProfileStore profileStore,
            RuleProvenanceStore provenanceStore,
            SemanticQueryDifferenceStore differenceStore,
            Clock clock) {
        this.modeling = modeling;
        this.dataSources = dataSources;
        this.semantics = semantics;
        this.profileStore = profileStore;
        this.provenanceStore = provenanceStore;
        this.differenceStore = differenceStore;
        this.clock = clock;
    }

    /**
     * 要采纳的规则。各列表为空表示不采纳该类规则。
     *
     * @param selectedCaseAliases {@code CASE WHEN} 的别名
     * @param selectedJoins 关联的指纹
     * @param selectedMetrics 指标公式的别名
     * @param selectedFilters 过滤条件的指纹
     * @param filterMetrics 把过滤条件加入草稿中的哪些指标；新采纳的指标总是带上原 SQL 的全部条件
     */
    public record AdoptRulesRequest(
            DatasetSpec draft,
            @Nullable String sql,
            @Nullable String sourceReference,
            @Nullable List<String> selectedCaseAliases,
            @Nullable List<String> selectedJoins,
            @Nullable List<String> selectedMetrics,
            @Nullable List<String> selectedFilters,
            @Nullable List<String> filterMetrics) {

        RuleAdoption.Selection selection() {
            return new RuleAdoption.Selection(
                    set(selectedCaseAliases),
                    set(selectedJoins),
                    set(selectedMetrics),
                    set(selectedFilters),
                    set(filterMetrics));
        }

        private static Set<String> set(@Nullable List<String> values) {
            return values == null ? Set.of() : new LinkedHashSet<>(values);
        }
    }

    /**
     * @param adoptedFilters 写成「指标:列」
     * @param notes 采纳后需要核对的事项
     */
    public record AdoptRulesResponse(
            DatasetSpec draft,
            List<String> adoptedFields,
            List<String> adoptedJoins,
            List<String> adoptedMetrics,
            List<String> adoptedFilters,
            List<String> notes,
            String sourceSqlHash) {}

    /**
     * @param kind 计算字段、关联、指标或过滤条件
     */
    public record DriftedRule(
            String kind,
            String fieldKey,
            String sourceReference,
            String recordedSqlHash,
            String currentSqlHash,
            Instant extractedAt) {}

    public record RuleDriftReport(
            String datasetKey,
            boolean hasDrift,
            @Nullable String currentSqlHash,
            int trackedRules,
            List<DriftedRule> driftedRules) {}

    public record QueryDifferenceRequest(
            @Nullable String sessionId,
            @Nullable String datasetKey,
            SemanticQuery original,
            SemanticQuery edited) {}

    public record RuleSuggestionRequest(@Nullable String sql, @Nullable String sourceReference) {}

    public record RuleSuggestionResponse(
            String datasetKey,
            String sourceReference,
            ExtractedSqlRules rules,
            List<RuleValidationGate.RejectedRule> rejected) {}

    /**
     * Extracts structured business rules from a custom SQL dataset's base SQL or a steward-supplied
     * read-only reference SQL, validating against synced metadata and all three anti-hallucination
     * gates without executing the SQL.
     */
    public RuleSuggestionResponse suggestRules(
            Scope scope, String datasetKey, @Nullable RuleSuggestionRequest request) {
        return validated(scope, datasetKey, request).response();
    }

    private static String stripped(@Nullable String text) {
        return text == null ? "" : text.strip();
    }

    /** A validated extraction together with the parsed source it came from. */
    private record Validated(
            RuleSuggestionResponse response,
            QueryRuleExtractor.ExtractionResult source,
            DataSourceType type) {}

    private Validated validated(
            Scope scope, String datasetKey, @Nullable RuleSuggestionRequest request) {
        requireSteward(scope);
        DatasetSpec draft = resolveDraft(scope, datasetKey);
        String given = request == null ? "" : stripped(request.sql());
        String rawSql = given.isEmpty() ? stripped(draft.base().sql()) : given;
        if (rawSql.isEmpty()) {
            throw new BiException(ErrorCode.INVALID_REQUEST, "请提供只读参考 SQL 或选择自定义 SQL 数据集");
        }
        DataSourceRecord source = dataSources.get(scope.tenant(), draft.dataSource());
        List<TableMeta> syncedTables = dataSources.tables(scope.tenant(), source.key());
        QueryRuleExtractor.ExtractionResult extracted =
                QueryRuleExtractor.extract(rawSql, syncedTables, source.type());
        RuleValidationGate.ValidationReport report =
                RuleValidationGate.validate(extracted.rules(), extracted.nodeIndex(), null);
        String ref = request == null ? "" : stripped(request.sourceReference());
        if (ref.isEmpty()) {
            ref = draft.base().customSql() ? "dataset:" + datasetKey : "reference_sql";
        }
        return new Validated(
                new RuleSuggestionResponse(datasetKey, ref, report.accepted(), report.rejected()),
                extracted,
                source.type());
    }

    /** 在服务端重新抽取并校验选中的规则，加入返回的草稿（不保存），并登记 {@link RuleProvenance} 用于检测漂移。有一条不能等价表达时全部不采纳。 */
    public AdoptRulesResponse adoptRules(
            Scope scope, String datasetKey, AdoptRulesRequest request) {
        requireSteward(scope);
        if (request == null || request.draft() == null) {
            throw new BiException(ErrorCode.INVALID_REQUEST, "请先选择要采纳的抽取规则");
        }
        RuleAdoption.Selection selected = request.selection();
        if (selected.cases().isEmpty()
                && selected.joins().isEmpty()
                && selected.metrics().isEmpty()
                && selected.filters().isEmpty()) {
            throw new BiException(ErrorCode.INVALID_REQUEST, "请先选择要采纳的抽取规则");
        }
        if (!datasetKey.equals(request.draft().key())) {
            throw new BiException(ErrorCode.INVALID_REQUEST, "草稿与当前数据集不一致");
        }
        Validated source =
                validated(
                        scope,
                        datasetKey,
                        new RuleSuggestionRequest(request.sql(), request.sourceReference()));
        RuleSuggestionResponse validated = source.response();
        RuleAdoption adoption =
                new RuleAdoption(
                        modeling,
                        provenanceStore,
                        scope,
                        semantics.current(scope),
                        request.draft(),
                        validated.rules(),
                        source.source(),
                        source.type());
        adoption.apply(selected);
        Instant now = clock.instant();
        String sourceType =
                request.draft().base().customSql() ? "CUSTOM_SQL_DATASET" : "REFERENCE_SQL";
        for (RuleAdoption.Adopted rule : adoption.adopted()) {
            provenanceStore.save(
                    scope.tenant(),
                    rule.kind(),
                    datasetKey + ":" + rule.name(),
                    new RuleProvenance(
                            sourceType,
                            validated.sourceReference(),
                            validated.rules().sourceSqlHash(),
                            rule.fingerprint(),
                            now));
        }
        return new AdoptRulesResponse(
                adoption.draft(),
                adoption.fields(),
                adoption.joins(),
                adoption.metrics(),
                adoption.filters(),
                adoption.notes(),
                validated.rules().sourceSqlHash());
    }

    /** Compares stored {@link RuleProvenance} hashes for {@code datasetKey} against current SQL. */
    public RuleDriftReport checkRuleDrift(
            Scope scope, String datasetKey, @Nullable String currentSql) {
        requireSteward(scope);
        DatasetSpec draft = resolveDraft(scope, datasetKey);
        List<StoredProvenance> stored =
                RuleAdoption.KINDS.keySet().stream()
                        .flatMap(kind ->
                                provenanceStore
                                        .listByPrefix(scope.tenant(), kind, datasetKey + ":")
                                        .stream())
                        .toList();
        String sql = currentSql != null && !currentSql.isBlank() ? currentSql : draft.base().sql();
        if (sql == null || sql.isBlank()) {
            return new RuleDriftReport(datasetKey, false, null, stored.size(), List.of());
        }
        DataSourceRecord source = dataSources.get(scope.tenant(), draft.dataSource());
        List<TableMeta> syncedTables = dataSources.tables(scope.tenant(), source.key());
        String currentHash =
                QueryRuleExtractor.extract(sql, syncedTables, source.type())
                        .rules()
                        .sourceSqlHash();
        List<DriftedRule> drifted = new ArrayList<>();
        String prefix = datasetKey + ":";
        for (StoredProvenance sp : stored) {
            if (!sp.provenance().sourceSqlHash().equals(currentHash)) {
                String fieldKey =
                        sp.objectKey().startsWith(prefix)
                                ? sp.objectKey().substring(prefix.length())
                                : sp.objectKey();
                drifted.add(
                        new DriftedRule(
                                Objects.requireNonNull(RuleAdoption.KINDS.get(sp.objectKind())),
                                fieldKey,
                                sp.provenance().sourceReference(),
                                sp.provenance().sourceSqlHash(),
                                currentHash,
                                sp.provenance().extractedAt()));
            }
        }
        return new RuleDriftReport(
                datasetKey, !drifted.isEmpty(), currentHash, stored.size(), List.copyOf(drifted));
    }

    /** Profiles the base physical table of {@code datasetKey} and persists sanitized profiles. */
    public List<FieldValueProfile> refreshValueProfiles(Scope scope, String datasetKey) {
        requireSteward(scope);
        DatasetSpec draft = resolveDraft(scope, datasetKey);
        if (draft.base().customSql()) {
            throw new BiException(ErrorCode.INVALID_REQUEST, "自定义 SQL 数据集暂不支持物理表值域画像");
        }
        DataSourceRecord source = dataSources.get(scope.tenant(), draft.dataSource());
        if (source.type() == DataSourceType.FILE) {
            throw new BiException(ErrorCode.INVALID_REQUEST, "文件数据源暂不支持值域画像");
        }
        TableMeta baseTable =
                dataSources.tables(scope.tenant(), source.key()).stream()
                        .filter(t -> t.name().equalsIgnoreCase(draft.base().table()))
                        .findFirst()
                        .orElseThrow(() -> new BiException(ErrorCode.NOT_FOUND, "未找到已同步的主表元数据"));
        Set<String> protectedCols = new LinkedHashSet<>();
        for (DatasetSpec.FieldSpec f : draft.fields()) {
            if (f.sensitivity() >= SENSITIVE_LEVEL && !f.calculated() && f.column() != null) {
                protectedCols.add(f.column().toLowerCase(Locale.ROOT));
            }
        }
        DataSource pool =
                dataSources
                        .pool(source.key())
                        .orElseThrow(() -> new BiException(ErrorCode.CONFLICT, "数据源连接池不可用，请先测试连接"));
        try (Connection conn = pool.getConnection()) {
            List<FieldValueProfile> profiles =
                    FieldValueProfiler.profileTable(
                            conn, scope.tenant(), source.key(), baseTable, protectedCols, clock);
            profileStore.replaceTable(scope.tenant(), source.key(), baseTable.name(), profiles);
            return profiles;
        } catch (SQLException ex) {
            throw new BiException(ErrorCode.INTERNAL, "值域画像采集失败，请稍后重试");
        }
    }

    /** Lists previously stored sanitized value profiles for {@code datasetKey} in current tenant. */
    public List<FieldValueProfile> listValueProfiles(Scope scope, String datasetKey) {
        requireSteward(scope);
        DatasetSpec draft = resolveDraft(scope, datasetKey);
        if (draft.base().customSql()) {
            return List.of();
        }
        return profileStore.listByTable(scope.tenant(), draft.dataSource(), draft.base().table());
    }

    /** Records a sanitized structural diff when a user edits an AI-generated SemanticQuery. */
    public DifferenceSummary recordQueryDifference(Scope scope, QueryDifferenceRequest request) {
        if (request == null || request.original() == null || request.edited() == null) {
            throw new BiException(ErrorCode.INVALID_REQUEST, "缺少原始或编辑后的语义查询");
        }
        SemanticQuery edited = request.edited();
        DifferenceSummary summary = SemanticQueryDifference.compare(request.original(), edited);
        if (!summary.empty()) {
            String dsKey = stripped(request.datasetKey());
            if (dsKey.isEmpty()) {
                dsKey = Objects.toString(edited.dataset(), "unknown");
            }
            differenceStore.record(
                    scope.tenant(),
                    request.sessionId(),
                    dsKey,
                    summary.signature(),
                    metricsOf(scope, edited),
                    summary.changes(),
                    scope.userId(),
                    clock.instant());
        }
        return summary;
    }

    /** 只保留当前用户看得到的指标标识，请求中的其他文本不入库。 */
    private String metricsOf(Scope scope, SemanticQuery query) {
        SemanticModel model = semantics.current(scope);
        return query.metrics().stream()
                .map(SemanticQuery.MetricRef::metric)
                .filter(key -> model.metric(key).isPresent())
                .distinct()
                .sorted()
                .limit(MAX_METRICS)
                .collect(Collectors.joining(","));
    }

    public record MetricName(String key, String name) {}

    /**
     * 一种反复出现的编辑方式。
     *
     * @param metrics 编辑后查询使用的指标，只含当前管理员看得到的
     */
    public record DifferenceItem(
            String signature,
            String datasetKey,
            List<MetricName> metrics,
            String metricKeys,
            long occurrences,
            long distinctUsers,
            List<SemanticQueryDifference.ChangeEntry> changes,
            Instant latestAt) {}

    /** 汇总尚未处理的编辑方式。处理后又出现的会重新列出，只统计处理之后的次数。 */
    public List<DifferenceItem> listDifferencePatterns(Scope scope, int days, int limit) {
        requireSteward(scope);
        int boundedDays = Math.max(1, Math.min(days, 365));
        int boundedLimit = Math.max(1, Math.min(limit, 100));
        Instant since = clock.instant().minus(boundedDays, ChronoUnit.DAYS);
        SemanticModel model = semantics.current(scope);
        return differenceStore.aggregatePatterns(scope.tenant(), since, boundedLimit).stream()
                .map(p ->
                        new DifferenceItem(
                                p.signature(),
                                p.datasetKey(),
                                names(scope, model, p.metrics()),
                                p.metrics(),
                                p.occurrences(),
                                p.distinctUsers(),
                                p.changes(),
                                p.latestAt()))
                .toList();
    }

    private static List<MetricName> names(Scope scope, SemanticModel model, String keys) {
        return Arrays.stream(keys.split(","))
                .flatMap(key -> model.metric(key).stream())
                .filter(m -> SemanticSearch.visible(model, m.domain(), scope))
                .map(m -> new MetricName(m.key(), m.name()))
                .toList();
    }

    /** 对一种编辑方式的处理。 */
    public enum ReviewState {
        /** 已处理，再次出现时重新列出。 */
        HANDLED,
        /** 不需要处理，不再列出。 */
        IGNORED,
        /** 撤销之前的处理。 */
        OPEN
    }

    public record DifferenceReviewRequest(
            String signature, String datasetKey, @Nullable String metricKeys, ReviewState state) {}

    public record DifferenceReview(
            String signature,
            String datasetKey,
            List<MetricName> metrics,
            String metricKeys,
            String state,
            String reviewedBy,
            Instant reviewedAt,
            List<SemanticQueryDifference.ChangeEntry> changes) {}

    /** 记录管理员对一种编辑方式的处理，不改动任何口径。 */
    public void reviewDifference(Scope scope, DifferenceReviewRequest request) {
        requireSteward(scope);
        if (request == null
                || request.signature() == null
                || request.datasetKey() == null
                || request.state() == null) {
            throw new BiException(ErrorCode.INVALID_REQUEST, "请选择要处理的编辑差异");
        }
        PatternId id =
                new PatternId(
                        request.signature(), request.datasetKey(), stripped(request.metricKeys()));
        if (!differenceStore.exists(scope.tenant(), id)) {
            throw new BiException(ErrorCode.NOT_FOUND, "这条编辑差异不存在");
        }
        if (request.state() == ReviewState.OPEN) {
            differenceStore.reopen(scope.tenant(), id);
        } else {
            differenceStore.review(
                    scope.tenant(), id, request.state().name(), scope.userId(), clock.instant());
        }
    }

    /** 最近处理过的编辑方式，可以恢复。 */
    public List<DifferenceReview> listDifferenceReviews(Scope scope) {
        requireSteward(scope);
        SemanticModel model = semantics.current(scope);
        return differenceStore.reviews(scope.tenant(), MAX_REVIEWS).stream()
                .map(r ->
                        new DifferenceReview(
                                r.id().signature(),
                                r.id().datasetKey(),
                                names(scope, model, r.id().metrics()),
                                r.id().metrics(),
                                r.state(),
                                r.reviewedBy(),
                                r.reviewedAt(),
                                r.changes()))
                .toList();
    }

    /**
     * Builds sanitized fallback-code notes keyed by dimension key for {@link
     * io.staffos.agent.nlq.SemanticQueryContextPacker}. Sensitive fields are always excluded.
     */
    public Map<String, String> fallbackNotesForDimensions(
            String tenant, SemanticModel model, Set<String> dimensionKeys) {
        if (dimensionKeys == null || dimensionKeys.isEmpty()) {
            return Map.of();
        }
        Map<String, String> out = new LinkedHashMap<>();
        for (Dataset ds : model.forTenant(tenant).datasets()) {
            if (ds.customSql() || ds.baseTable().isBlank()) {
                continue;
            }
            List<FieldValueProfile> profiles = null;
            for (DatasetField field : ds.fields()) {
                String dim = field.dimension();
                if (dim == null
                        || !dimensionKeys.contains(dim)
                        || out.containsKey(dim)
                        || field.sensitivity() >= SENSITIVE_LEVEL) {
                    continue;
                }
                String colName = extractBaseColumn(ds.baseAlias(), field.expr());
                if (colName == null) {
                    continue;
                }
                if (profiles == null) {
                    profiles = profileStore.listByTable(tenant, ds.dataSource(), ds.baseTable());
                }
                for (FieldValueProfile p : profiles) {
                    if (!p.protectedColumn()
                            && p.columnName().equalsIgnoreCase(colName)
                            && !p.fallbackCodes().isEmpty()) {
                        String note =
                                FallbackValueDetector.formatNote(
                                        p.fallbackCodes(), p.sampledRows());
                        if (!note.isBlank()) {
                            out.put(dim, note);
                        }
                    }
                }
            }
        }
        return out;
    }

    private static @Nullable String extractBaseColumn(String baseAlias, String expr) {
        if (expr == null || baseAlias == null) {
            return null;
        }
        String prefix = baseAlias + ".";
        if (expr.startsWith(prefix) && expr.indexOf(' ') < 0 && expr.indexOf('(') < 0) {
            return expr.substring(prefix.length());
        }
        return null;
    }

    private DatasetSpec resolveDraft(Scope scope, String datasetKey) {
        DatasetSpec draft = modeling.get(scope.tenant(), datasetKey).draft();
        if (!SemanticSearch.visible(semantics.current(scope), draft.domain(), scope)) {
            throw new BiException(ErrorCode.PERMISSION_DENIED, "无权访问该业务域的数据集");
        }
        return draft;
    }

    private static void requireSteward(Scope scope) {
        if (!scope.isAdmin() && !scope.hasRole(Scope.DATA_STEWARD)) {
            throw new BiException(ErrorCode.PERMISSION_DENIED, "仅数据管理员或平台管理员可执行此操作");
        }
    }
}
