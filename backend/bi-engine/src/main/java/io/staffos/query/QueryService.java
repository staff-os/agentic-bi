package io.staffos.query;

import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationRegistry;
import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.common.Hashing;
import io.staffos.common.Ids;
import io.staffos.common.Scope;
import io.staffos.query.compile.CompiledQuery;
import io.staffos.query.compile.SemanticCompiler;
import io.staffos.query.exec.DataVersions;
import io.staffos.query.exec.QueryExecutor;
import io.staffos.query.exec.RowSet;
import io.staffos.query.protocol.QueryParser;
import io.staffos.query.protocol.SemanticQuery;
import io.staffos.query.result.FreshnessLookup;
import io.staffos.query.result.Lineage;
import io.staffos.query.result.QueryResult;
import io.staffos.query.result.ResultCache;
import io.staffos.query.result.ResultStore;
import io.staffos.query.result.UsageNote;
import io.staffos.semantic.model.Dataset;
import io.staffos.semantic.model.SemanticModel;
import io.staffos.semantic.model.UsageRule;
import io.staffos.semantic.service.SemanticRepository;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * Entry point for semantic queries: parse, compile, serve from cache or execute, store the full
 * result and return a preview with lineage. Every execution is observed (timer + trace span).
 */
public final class QueryService {
  /** 分析整页的行数上限。 */
  public static final int PAGE_ROWS = 1000;

  private final SemanticRepository semantics;
  private final SemanticCompiler compiler;
  private final QueryExecutor executor;
  private final ResultCache cache;
  private final ResultStore store;
  private final QueryLimits limits;
  private final ObservationRegistry observations;
  private final DataVersions versions;
  private final FreshnessLookup freshness;
  private final QueryParser parser = new QueryParser();

  public QueryService(
      SemanticRepository semantics,
      SemanticCompiler compiler,
      QueryExecutor executor,
      ResultCache cache,
      ResultStore store,
      QueryLimits limits,
      ObservationRegistry observations) {
    this(
        semantics,
        compiler,
        executor,
        cache,
        store,
        limits,
        observations,
        executor::dataVersion,
        FreshnessLookup.NONE);
  }

  public QueryService(
      SemanticRepository semantics,
      SemanticCompiler compiler,
      QueryExecutor executor,
      ResultCache cache,
      ResultStore store,
      QueryLimits limits,
      ObservationRegistry observations,
      DataVersions versions,
      FreshnessLookup freshness) {
    this.versions = versions;
    this.freshness = freshness;
    this.semantics = semantics;
    this.compiler = compiler;
    this.executor = executor;
    this.cache = cache;
    this.store = store;
    this.limits = limits;
    this.observations = observations;
  }

  public QueryParser parser() {
    return parser;
  }

  /** The day relative periods are counted from. */
  public java.time.LocalDate today() {
    return compiler.today();
  }

  /** Compiles without executing; used for explain, replay verification and tests. */
  public CompiledQuery compile(SemanticQuery query, Scope scope) {
    return compile(query, semantics.current(scope.tenant()), scope);
  }

  /** Compiles against a given model snapshot (for verifying a candidate change). */
  public CompiledQuery compile(SemanticQuery query, SemanticModel model, Scope scope) {
    return compiler.compile(
        query, model, scope, new SemanticCompiler.Limits(limits.defaultLimit(), limits.maxLimit()));
  }

  /** Parses, compiles and runs a query for a user. */
  public QueryResult execute(SemanticQuery query, Scope scope) {
    return cached(compile(query, scope), scope, new Rows(limits.previewRows(), Integer.MAX_VALUE));
  }

  /** 看板组件的整页数据：返回查询行数上限内的全部行，并使用结果缓存。为区分“正好达到上限”与“还有更多行”，执行时多取一行，多出的行不进入结果、下载和缓存。 */
  public QueryResult page(SemanticQuery query, Scope scope) {
    int limit = Objects.requireNonNullElse(query.limit(), limits.defaultLimit());
    boolean probe = limit < limits.maxLimit();
    CompiledQuery compiled = compile(probe ? query.withLimit(limit + 1) : query, scope);
    return cached(compiled, scope, new Rows(limit, limit));
  }

  /**
   * 一次取数返回和暂存的行数。
   *
   * @param shown 随结果返回的行数
   * @param kept 暂存供下载的行数
   */
  private record Rows(int shown, int kept) {}

  private QueryResult cached(CompiledQuery compiled, Scope scope, Rows rows) {
    requireAllowed(notes(compiled, scope));
    String dataVersion = versions.version(compiled.dataSource());
    String key =
        Hashing.shortSha256(
            compiled.fingerprint()
                + "|"
                // Row rules can name single users, which only shows in the filters of the SQL.
                + compiled.sqlHash()
                + "|"
                + compiled.calibers()
                + "|"
                + compiled.aclFingerprint()
                + "|"
                + compiled.modelVersion()
                + "|"
                + dataVersion
                + "|"
                + rows);
    String cacheMode = compiled.query().effectiveOptions().cache();
    if (!"bypass".equals(cacheMode)) {
      Optional<QueryResult> hit = cache.get(key);
      // The caller downloads under their own id; without stored rows the entry counts as a miss.
      Optional<String> own = hit.flatMap(r -> store.share(r.resultId(), scope));
      if (own.isPresent()) {
        return current(hit.get().asCached(own.get()), compiled, scope);
      }
      if ("only".equals(cacheMode)) {
        throw new BiException(ErrorCode.NOT_FOUND, "No cached result for this query");
      }
    }
    QueryResult result =
        Observation.createNotStarted("bi.query", observations)
            .lowCardinalityKeyValue("dataSource", compiled.dataSource())
            .lowCardinalityKeyValue("datasets", String.join(",", compiled.datasets()))
            .highCardinalityKeyValue("fingerprint", compiled.fingerprint())
            .observe(() -> run(compiled, scope, dataVersion, rows));
    cache.put(key, Objects.requireNonNull(result));
    return current(result, compiled, scope);
  }

  /** The result with freshness and usage notes as of now (cached results included). */
  private QueryResult current(QueryResult r, CompiledQuery compiled, Scope scope) {
    return r.asOfNow(
        freshness.of(scope.tenant(), compiled.datasets()).stream()
            .map(f -> joinsRepeatedKeys(compiled, f.dataset()) ? f.withRepeatedKeys() : f)
            .toList(),
        notes(compiled, scope));
  }

  /**
   * Whether the query itself reads a joined table with repeated keys; unused joins are left out.
   */
  private boolean joinsRepeatedKeys(CompiledQuery compiled, String dataset) {
    Set<String> repeated = freshness.repeatedJoins(dataset);
    if (repeated.isEmpty()) {
      return false;
    }
    Dataset ds = semantics.current().dataset(dataset).orElse(null);
    return ds != null
        && compiled.fieldTraces().stream()
            .filter(t -> t.dataset().equals(dataset))
            .flatMap(t -> ds.field(t.fieldKey()).stream())
            .anyMatch(f -> f.uses().stream().anyMatch(repeated::contains));
  }

  /**
   * Runs a query against a given model snapshot, bypassing the cache. Used to replay verified
   * queries under a candidate caliber before it is activated.
   */
  public QueryResult execute(SemanticQuery query, SemanticModel model, Scope scope) {
    CompiledQuery compiled = compile(query, model, scope);
    var rows = new Rows(limits.previewRows(), Integer.MAX_VALUE);
    return run(compiled, scope, versions.version(compiled.dataSource()), rows);
  }

  /** 分析台窗口和交叉表需要本次受权查询的整页数据，不能对聊天预览做二次计算。 */
  public QueryResult analysisPage(SemanticQuery query, Scope scope) {
    var compiled = compile(query, scope);
    requireAllowed(notes(compiled, scope));
    var rows = new Rows(PAGE_ROWS, Integer.MAX_VALUE);
    return current(
        run(compiled, scope, versions.version(compiled.dataSource()), rows), compiled, scope);
  }

  /** 用追加计算列后的整页数据替换本次查询暂存的结果，使下载内容与页面一致。 */
  public void replaceRows(QueryResult result, List<Map<String, Object>> rows, Scope scope) {
    store.put(
        result.resultId(),
        new ResultStore.Stored(scope.userId(), scope.tenant(), rows, result.lineage()));
  }

  private QueryResult run(CompiledQuery compiled, Scope scope, String dataVersion, Rows rows) {
    Integer askedMs = compiled.query().effectiveOptions().timeoutMs();
    Duration timeout = askedMs == null ? limits.timeout() : Duration.ofMillis(askedMs);
    if (timeout.compareTo(limits.maxTimeout()) > 0) {
      timeout = limits.maxTimeout();
    }
    RowSet rs =
        executor.execute(
            compiled.dataSource(),
            compiled.sql(),
            compiled.params(),
            timeout,
            compiled.limit() + (compiled.hasTotalRow() ? 1 : 0));
    List<Map<String, Object>> detail = new ArrayList<>();
    Map<String, Object> total = null;
    for (Map<String, Object> row : rs.rows()) {
      Object flag = row.get("bi_is_total");
      Map<String, Object> clean = new LinkedHashMap<>(row);
      clean.remove("bi_is_total");
      compiled.masks().forEach((col, mask) -> clean.computeIfPresent(col, (k, v) -> mask.apply(v)));
      if (flag != null && ((Number) flag).intValue() == 1) {
        total = clean;
      } else {
        detail.add(clean);
      }
    }
    boolean truncated = detail.size() >= compiled.limit();
    if (detail.size() > rows.kept()) {
      detail = new ArrayList<>(detail.subList(0, rows.kept()));
    }
    Lineage lineage =
        new Lineage(
            compiled.fingerprint(),
            compiled.sqlHash(),
            compiled.calibers(),
            compiled.datasets(),
            compiled.resolvedTime(),
            dataVersion,
            compiled.aclFingerprint(),
            compiled.modelVersion(),
            false,
            compiled.metricTraces(),
            compiled.fieldTraces(),
            compiled.rowFilters(),
            compiled.maskedFields(),
            compiled.params().stream().map(String::valueOf).toList());
    String resultId = Ids.newId("res");
    store.put(resultId, new ResultStore.Stored(scope.userId(), scope.tenant(), detail, lineage));
    List<Map<String, Object>> preview = detail.subList(0, Math.min(rows.shown(), detail.size()));
    return new QueryResult(
        "ok",
        compiled.columns(),
        preview,
        total,
        detail.size(),
        truncated,
        resultId,
        lineage,
        compiled.warnings(),
        false,
        compiled.sql(),
        List.of(),
        List.of());
  }

  /** Full rows of a stored result, checked against the caller and the rules in force now. */
  public ResultStore.Stored result(String resultId, Scope scope) {
    ResultStore.Stored stored = store.get(resultId, scope);
    requireAllowed(notes(stored.lineage(), scope));
    return stored;
  }

  /** The usage notes that go with figures of the given origin. */
  public List<UsageNote> notes(Lineage from, Scope scope) {
    return UsageRules.of(
        semantics.current(), from.metrics(), from.fields(), from.resolvedTime(), scope);
  }

  /** Compiles a query and refuses one whose figures the tenant does not give out. */
  public void requireAnswerable(SemanticQuery query, SemanticModel model, Scope scope) {
    requireAllowed(notes(compile(query, model, scope), scope));
  }

  private List<UsageNote> notes(CompiledQuery q, Scope scope) {
    return UsageRules.of(
        semantics.current(), q.metricTraces(), q.fieldTraces(), q.resolvedTime(), scope);
  }

  private static void requireAllowed(List<UsageNote> notes) {
    for (UsageNote n : notes) {
      if (n.level() == UsageRule.Level.BLOCK) {
        throw new BiException(ErrorCode.USAGE_BLOCKED, n.text());
      }
    }
  }
}
