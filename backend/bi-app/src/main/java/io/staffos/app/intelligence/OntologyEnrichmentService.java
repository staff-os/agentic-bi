package io.staffos.app.intelligence;

import io.staffos.app.store.FieldValueProfileStore;
import io.staffos.app.store.RuleProvenanceStore;
import io.staffos.app.store.RuleProvenanceStore.StoredProvenance;
import io.staffos.app.store.SemanticQueryDifferenceStore;
import io.staffos.app.store.SemanticQueryDifferenceStore.DifferencePattern;
import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.common.Scope;
import io.staffos.datasource.DataSourceRecord;
import io.staffos.datasource.DataSourceService;
import io.staffos.datasource.DataSourceType;
import io.staffos.datasource.FieldValueProfile;
import io.staffos.datasource.TableMeta;
import io.staffos.datasource.jdbc.CaseExpressionWriter.UnsupportedRule;
import io.staffos.datasource.jdbc.ExtractedSqlRules;
import io.staffos.datasource.jdbc.ExtractedSqlRules.CaseRuleGroup;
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
import io.staffos.semantic.model.Dimension;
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
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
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

  public record AdoptRulesRequest(
      DatasetSpec draft,
      @Nullable String sql,
      @Nullable String sourceReference,
      List<String> selectedCaseAliases) {}

  public record AdoptRulesResponse(
      DatasetSpec draft, List<String> adoptedFields, String sourceSqlHash) {}

  public record DriftedRule(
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

  /** A validated extraction together with the parsed source it came from. */
  private record Validated(
      RuleSuggestionResponse response,
      QueryRuleExtractor.ExtractionResult source,
      DataSourceType type) {}

  private Validated validated(
      Scope scope, String datasetKey, @Nullable RuleSuggestionRequest request) {
    requireSteward(scope);
    DatasetSpec draft = resolveDraft(scope, datasetKey);
    String rawSql =
        request != null && request.sql() != null && !request.sql().isBlank()
            ? request.sql()
            : draft.base().sql();
    if (rawSql == null || rawSql.isBlank()) {
      throw new BiException(ErrorCode.INVALID_REQUEST, "请提供只读参考 SQL 或选择自定义 SQL 数据集");
    }
    DataSourceRecord source = dataSources.get(scope.tenant(), draft.dataSource());
    List<TableMeta> syncedTables = dataSources.tables(scope.tenant(), source.key());
    QueryRuleExtractor.ExtractionResult extracted =
        QueryRuleExtractor.extract(rawSql, syncedTables, source.type());
    RuleValidationGate.ValidationReport report =
        RuleValidationGate.validate(extracted.rules(), extracted.nodeIndex(), null);
    String ref =
        request != null && request.sourceReference() != null && !request.sourceReference().isBlank()
            ? request.sourceReference().strip()
            : (draft.base().customSql() ? "dataset:" + datasetKey : "reference_sql");
    return new Validated(
        new RuleSuggestionResponse(datasetKey, ref, report.accepted(), report.rejected()),
        extracted,
        source.type());
  }

  /**
   * Re-extracts and validates selected {@code CASE WHEN} rules server-side, adds them to the
   * returned draft as calculated fields that compile on its data source (without auto-saving), and
   * persists {@link RuleProvenance} for drift detection. Nothing is adopted when one of them cannot
   * be written as a calculated field.
   */
  public AdoptRulesResponse adoptRules(Scope scope, String datasetKey, AdoptRulesRequest request) {
    requireSteward(scope);
    if (request == null
        || request.draft() == null
        || request.selectedCaseAliases() == null
        || request.selectedCaseAliases().isEmpty()) {
      throw new BiException(ErrorCode.INVALID_REQUEST, "请先选择要采纳的抽取规则");
    }
    resolveDraft(scope, datasetKey);
    Validated source =
        validated(
            scope, datasetKey, new RuleSuggestionRequest(request.sql(), request.sourceReference()));
    RuleSuggestionResponse validated = source.response();
    Set<String> wanted = new LinkedHashSet<>(request.selectedCaseAliases());
    Set<String> dimensions =
        semantics.current(scope).dimensions().stream()
            .map(Dimension::key)
            .collect(Collectors.toSet());
    DatasetSpec next = request.draft();
    List<CaseRuleGroup> adopted = new ArrayList<>();
    List<String> problems = new ArrayList<>();
    for (CaseRuleGroup group : validated.rules().caseGroups()) {
      if (!wanted.remove(group.targetAlias())) {
        continue;
      }
      boolean replaces =
          provenanceStore
              .find(scope.tenant(), "DATASET_FIELD", datasetKey + ":" + group.targetAlias())
              .isPresent();
      try {
        next = AdoptedRules.add(next, group, source.source(), source.type(), replaces, dimensions);
        adopted.add(group);
      } catch (UnsupportedRule e) {
        problems.add("「" + group.targetAlias() + "」" + e.getMessage());
      }
    }
    wanted.forEach(alias -> problems.add("「" + alias + "」未通过三道关校验或不存在"));
    // 有一条不能采纳就都不采纳，由用户取消勾选后重试。
    if (!problems.isEmpty()) {
      throw new BiException(
          ErrorCode.INVALID_REQUEST, "以下规则不能采纳为计算字段：" + String.join("；", problems));
    }
    Instant now = clock.instant();
    String sourceType = next.base().customSql() ? "CUSTOM_SQL_DATASET" : "REFERENCE_SQL";
    for (CaseRuleGroup group : adopted) {
      provenanceStore.save(
          scope.tenant(),
          "DATASET_FIELD",
          datasetKey + ":" + group.targetAlias(),
          new RuleProvenance(
              sourceType,
              validated.sourceReference(),
              validated.rules().sourceSqlHash(),
              group.nodeFingerprint(),
              now));
    }
    return new AdoptRulesResponse(
        next,
        adopted.stream().map(CaseRuleGroup::targetAlias).toList(),
        validated.rules().sourceSqlHash());
  }

  /** Compares stored {@link RuleProvenance} hashes for {@code datasetKey} against current SQL. */
  public RuleDriftReport checkRuleDrift(
      Scope scope, String datasetKey, @Nullable String currentSql) {
    requireSteward(scope);
    DatasetSpec draft = resolveDraft(scope, datasetKey);
    List<StoredProvenance> stored =
        provenanceStore.listByPrefix(scope.tenant(), "DATASET_FIELD", datasetKey + ":");
    String sql = currentSql != null && !currentSql.isBlank() ? currentSql : draft.base().sql();
    if (sql == null || sql.isBlank()) {
      return new RuleDriftReport(datasetKey, false, null, stored.size(), List.of());
    }
    DataSourceRecord source = dataSources.get(scope.tenant(), draft.dataSource());
    List<TableMeta> syncedTables = dataSources.tables(scope.tenant(), source.key());
    String currentHash =
        QueryRuleExtractor.extract(sql, syncedTables, source.type()).rules().sourceSqlHash();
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
    DifferenceSummary summary =
        SemanticQueryDifference.compare(request.original(), request.edited());
    if (!summary.empty()) {
      String dsKey =
          request.datasetKey() != null && !request.datasetKey().isBlank()
              ? request.datasetKey().strip()
              : (request.edited().dataset() != null ? request.edited().dataset() : "unknown");
      differenceStore.record(
          scope.tenant(),
          request.sessionId(),
          dsKey,
          summary.signature(),
          summary.changes(),
          scope.userId(),
          clock.instant());
    }
    return summary;
  }

  /** Aggregates recurring structural query-edit patterns for steward governance review. */
  public List<DifferencePattern> listDifferencePatterns(Scope scope, int days, int limit) {
    requireSteward(scope);
    int boundedDays = Math.max(1, Math.min(days, 365));
    int boundedLimit = Math.max(1, Math.min(limit, 100));
    Instant since = clock.instant().minus(boundedDays, ChronoUnit.DAYS);
    return differenceStore.aggregatePatterns(scope.tenant(), since, boundedLimit);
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
            String note = FallbackValueDetector.formatNote(p.fallbackCodes(), p.sampledRows());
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
