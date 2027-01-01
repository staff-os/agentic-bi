package io.staffos.query;

import io.micrometer.observation.ObservationRegistry;
import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.common.Hashing;
import io.staffos.common.Ids;
import io.staffos.common.OperationContext.Stage;
import io.staffos.common.Scope;
import io.staffos.query.compile.CompiledQuery;
import io.staffos.query.compile.SemanticCompiler;
import io.staffos.query.compile.ValueQuery;
import io.staffos.query.exec.DataVersions;
import io.staffos.query.exec.QueryExecutor;
import io.staffos.query.exec.QueryMeasurements;
import io.staffos.query.exec.QueryMeasurements.Cache;
import io.staffos.query.exec.QueryMeasurements.Lookup;
import io.staffos.query.exec.QueryMeasurements.Path;
import io.staffos.query.exec.QueryScheduler.Kind;
import io.staffos.query.exec.RowSet;
import io.staffos.query.protocol.QueryParser;
import io.staffos.query.protocol.SemanticQuery;
import io.staffos.query.result.FreshnessLookup;
import io.staffos.query.result.Lineage;
import io.staffos.query.result.QualityLookup;
import io.staffos.query.result.QueryChecks;
import io.staffos.query.result.QueryQuality;
import io.staffos.query.result.QueryResult;
import io.staffos.query.result.ResultCache;
import io.staffos.query.result.ResultStore;
import io.staffos.query.time.HolidayCalendar;
import io.staffos.query.time.Today;
import io.staffos.semantic.model.SemanticModel;
import io.staffos.semantic.service.SemanticRepository;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/** 语义查询入口。分别记录请求、查询阶段和缓存结果，不将查询内容或物理标识写入观测。 */
public final class QueryService implements Today {
    /** 分析整页的行数上限。 */
    public static final int PAGE_ROWS = 1000;

    private final SemanticRepository semantics;
    private final SemanticCompiler compiler;
    private final QueryExecutor executor;
    private final ResultCache cache;
    private final ResultStore store;
    private final QueryLimits limits;
    private final QueryMeasurements measurements;
    private final DataVersions versions;
    private final FreshnessLookup freshness;
    private final QualityLookup quality;

    /** 查询附属信息的只读来源，由应用层注入。 */
    public record Metadata(
            DataVersions versions, FreshnessLookup freshness, QualityLookup quality) {}

    private final QueryParser parser = new QueryParser();
    private final ValueCache valueCache = new ValueCache();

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
        this(
                semantics,
                compiler,
                executor,
                cache,
                store,
                limits,
                observations,
                new Metadata(versions, freshness, QualityLookup.NONE));
    }

    public QueryService(
            SemanticRepository semantics,
            SemanticCompiler compiler,
            QueryExecutor executor,
            ResultCache cache,
            ResultStore store,
            QueryLimits limits,
            ObservationRegistry observations,
            Metadata metadata) {
        this.versions = metadata.versions();
        this.freshness = metadata.freshness();
        this.quality = metadata.quality();
        this.semantics = semantics;
        this.compiler = compiler;
        this.executor = executor;
        this.cache = cache;
        this.store = store;
        this.limits = limits;
        this.measurements = new QueryMeasurements(observations);
    }

    public QueryParser parser() {
        return parser;
    }

    @Override
    public HolidayCalendar holidays(String tenant) {
        return compiler.time().holidays(tenant);
    }

    /** The day relative periods are counted from. */
    @Override
    public java.time.LocalDate today() {
        return compiler.today();
    }

    /** The dates a range covers today, resolved the way queries resolve it. */
    @Override
    public io.staffos.query.time.ResolvedTime.Period period(
            io.staffos.query.protocol.TimeSpec.@org.jspecify.annotations.Nullable TimeRange range) {
        return compiler.period(range);
    }

    /** Compiles without executing; used for explain, replay verification and tests. */
    public boolean coversScope(
            SemanticModel model, String metric, Scope scope, Map<String, List<String>> values) {
        return compiler.coversScope(model, metric, scope, values);
    }

    public CompiledQuery compile(SemanticQuery query, Scope scope) {
        return compile(query, semantics.current(scope), scope);
    }

    /** Compiles against a given model snapshot (for verifying a candidate change). */
    public CompiledQuery compile(SemanticQuery query, SemanticModel model, Scope scope) {
        return compile(query, model, scope, limits.maxLimit());
    }

    private CompiledQuery compile(
            SemanticQuery query, SemanticModel model, Scope scope, int maxLimit) {
        return measurements.stage(
                Stage.COMPILE,
                () ->
                        compiler.compile(
                                query,
                                model,
                                scope,
                                new SemanticCompiler.Limits(limits.defaultLimit(), maxLimit)));
    }

    /** Parses, compiles and runs a query for a user. */
    public QueryResult execute(SemanticQuery query, Scope scope) {
        return answer(query, scope).result();
    }

    /**
     * 轻量级内部探测查询（用于对比期覆盖检查等）：沿用完整的编译、权限、行过滤、并发调度与结果缓存，
     * 但不写入跨实例下载存储、不额外查询时效与质量记录。
     */
    public QueryResult probe(SemanticQuery query, Scope scope) {
        return measurements.request(
                Path.EXECUTE,
                () -> {
                    var compiled = compile(query, scope);
                    String dataVersion = versions.version(compiled.dataSource());
                    var rows =
                            new Rows(limits.previewRows(), Integer.MAX_VALUE, false, Kind.SEMANTIC);
                    String key = "probe|" + cacheKey(compiled, dataVersion, rows);
                    String requested = compiled.query().effectiveOptions().cache();
                    String cacheMode =
                            compiled.snapshotCutoff() != null && !"only".equals(requested)
                                    ? "bypass"
                                    : requested;
                    if (!"bypass".equals(cacheMode)) {
                        var hit = measurements.stage(Stage.CACHE, () -> cache.get(key));
                        if (hit.isPresent()) {
                            return hit.get();
                        }
                        if ("only".equals(cacheMode)) {
                            throw new BiException(
                                    ErrorCode.NOT_FOUND, "No cached result for this query");
                        }
                    }
                    QueryResult result =
                            measurements.execution(
                                    () -> run(compiled, scope, dataVersion, rows, false));
                    cache.put(key, Objects.requireNonNull(result));
                    return result;
                });
    }

    /** 问数需要同时保存用户原始要求和引擎本次真正采用的范围。 */
    public record Answer(SemanticQuery effective, QueryResult result) {}

    public Answer answer(SemanticQuery query, Scope scope) {
        return measurements.request(
                Path.EXECUTE,
                () -> {
                    var compiled = compile(query, scope);
                    var result =
                            cached(
                                    compiled,
                                    scope,
                                    new Rows(limits.previewRows(), Integer.MAX_VALUE));
                    return new Answer(compiled.effective(result.lineage().resolvedTime()), result);
                });
    }

    /** 看板组件的整页数据：返回查询行数上限内的全部行，并使用结果缓存。为区分“正好达到上限”与“还有更多行”，执行时多取一行，多出的行不进入结果、下载和缓存。 */
    public QueryRows page(SemanticQuery query, Scope scope) {
        return measurements.request(
                Path.PAGE,
                () -> {
                    int limit = Objects.requireNonNullElse(query.limit(), limits.defaultLimit());
                    boolean probe = limit < limits.maxLimit();
                    CompiledQuery compiled =
                            compile(probe ? query.withLimit(limit + 1) : query, scope);
                    var result = cached(compiled, scope, new Rows(limit, limit, false, Kind.PAGE));
                    return new QueryRows(result, null);
                });
    }

    /**
     * 一次取数返回和暂存的行数。
     *
     * @param shown 随结果返回的行数
     * @param kept 暂存供下载的行数
     */
    private record Rows(int shown, int kept, boolean exact, Kind kind) {
        Rows(int shown, int kept) {
            this(shown, kept, false, Kind.SEMANTIC);
        }
    }

    private QueryResult cached(CompiledQuery compiled, Scope scope, Rows rows) {
        String dataVersion = versions.version(compiled.dataSource());
        String key = cacheKey(compiled, dataVersion, rows);
        // 新快照可能比后台记录的数据版本先到达。普通最新查询重新选日，显式只读缓存仍严格遵守。
        String requested = compiled.query().effectiveOptions().cache();
        String cacheMode =
                compiled.snapshotCutoff() != null && !"only".equals(requested)
                        ? "bypass"
                        : requested;
        var hit = measurements.cache(() -> lookup(key, scope, cacheMode));
        if (hit.isPresent()) {
            return current(hit.get(), compiled, scope);
        }
        if ("only".equals(cacheMode)) {
            throw new BiException(ErrorCode.NOT_FOUND, "No cached result for this query");
        }
        QueryResult result = measurements.execution(() -> run(compiled, scope, dataVersion, rows));
        cache.put(key, Objects.requireNonNull(result));
        return current(result, compiled, scope);
    }

    private Lookup<Optional<QueryResult>> lookup(String key, Scope scope, String mode) {
        if ("bypass".equals(mode)) {
            return new Lookup<>(Cache.BYPASS, Optional.empty());
        }
        var hit = measurements.stage(Stage.CACHE, () -> cache.get(key));
        if (hit.isPresent()) {
            // 只有为当前用户登记独立访问权后才算一次命中。
            var ref =
                    measurements.stage(Stage.SHARE, () -> store.share(hit.get().resultId(), scope));
            if (ref.isPresent()) {
                return new Lookup<>(Cache.HIT, Optional.of(hit.get().asCached(ref.get())));
            }
        }
        Cache miss = hit.isPresent() ? Cache.UNAVAILABLE : Cache.MISS;
        return new Lookup<>("only".equals(mode) ? Cache.ONLY_MISS : miss, Optional.empty());
    }

    /** The result with the datasets' freshness as of now (cached results included). */
    private QueryResult current(QueryResult r, CompiledQuery compiled, Scope scope) {
        return assessed(
                r.withFreshness(freshness.of(scope.tenant(), compiled.datasets())),
                compiled,
                scope);
    }

    private QueryResult assessed(QueryResult result, CompiledQuery compiled, Scope scope) {
        String version = result.lineage().dataAsOf();
        var targets = compiled.targetsFor(result.lineage().resolvedTime());
        var status = assess(targets, scope, version);
        QueryChecks.observe(targets, version, status);
        return result.withQuality(status);
    }

    public @Nullable QueryQuality recheck(Scope scope, List<QueryChecks.Probe> probes) {
        return measurements.stage(Stage.QUALITY, () -> QueryChecks.recheck(quality, scope, probes));
    }

    /** 只读检查记录，适用于定时任务等待判断，不查询业务库。 */
    public @Nullable QueryQuality qualityFor(CompiledQuery compiled, Scope scope, String version) {
        return assess(compiled.targetsFor(null), scope, version);
    }

    private @Nullable QueryQuality assess(
            List<QualityLookup.Target> targets, Scope scope, String version) {
        try {
            return measurements.stage(Stage.QUALITY, () -> quality.assess(scope, targets, version));
        } catch (RuntimeException unavailable) {
            return QueryQuality.unavailable();
        }
    }

    public @Nullable QueryQuality qualityFor(SemanticQuery query, Scope scope) {
        CompiledQuery compiled = compile(query, scope);
        return qualityFor(compiled, scope, versions.version(compiled.dataSource()));
    }

    /**
     * Runs a query against a given model snapshot, bypassing the cache. Returns the preview rows.
     */
    public QueryResult execute(SemanticQuery query, SemanticModel model, Scope scope) {
        return measurements.request(
                Path.SNAPSHOT,
                () -> {
                    CompiledQuery compiled = compile(query, model, scope);
                    var rows =
                            new Rows(limits.previewRows(), Integer.MAX_VALUE, false, Kind.SNAPSHOT);
                    return assessed(
                            run(compiled, scope, versions.version(compiled.dataSource()), rows),
                            compiled,
                            scope);
                });
    }

    /**
     * 在指定的语义模型上取回全部行，不使用缓存。{@link #execute(SemanticQuery, SemanticModel, Scope)}
     * 只返回预览行，对结果求和时须用这个方法。查询没有写行数时放宽到系统上限，并多取一行来区分“正好达到上限”与“还有更多行”，仍取不完时结果标记为截断，多出的行不返回。
     */
    public QueryRows allRows(SemanticQuery query, SemanticModel model, Scope scope) {
        return allRows(query, model, scope, false);
    }

    /** 受权财务核对使用精确十进制，不缓存也不开放下载地址。 */
    public QueryRows allRows(SemanticQuery query, SemanticModel model, Scope scope, boolean exact) {
        return measurements.request(
                Path.ALL_ROWS,
                () -> {
                    if (exact
                            && (query.limit() != null
                                    || query.metrics().size() != 1
                                    || !query.derived().isEmpty())) {
                        throw new BiException(ErrorCode.INVALID_QUERY, "对账需要一项完整的原子度量");
                    }
                    boolean probe = query.limit() == null;
                    int limit = Objects.requireNonNullElse(query.limit(), limits.maxLimit());
                    CompiledQuery compiled =
                            probe
                                    ? measurements.stage(
                                            Stage.COMPILE,
                                            () ->
                                                    compiler.compile(
                                                            query.withLimit(limit + 1),
                                                            model,
                                                            scope,
                                                            new SemanticCompiler.Limits(
                                                                    limits.defaultLimit(),
                                                                    limit + 1,
                                                                    exact)))
                                    : compile(query, model, scope);
                    var result =
                            assessed(
                                    run(
                                            compiled,
                                            scope,
                                            versions.version(compiled.dataSource()),
                                            new Rows(limit, limit, exact, Kind.ALL_ROWS)),
                                    compiled,
                                    scope);
                    return new QueryRows(result, query.limit());
                });
    }

    /** 分析台窗口和交叉表需要本次受权查询的整页数据，不能对聊天预览做二次计算。 */
    public QueryResult analysisPage(SemanticQuery query, Scope scope) {
        return analysisData(query, scope).result();
    }

    /** 保留本次编译的脱敏列键，避免后续分组使用展示名反查或再次编译。 */
    public record AnalysisPage(QueryRows data, Set<String> maskedColumns) {
        public QueryResult result() {
            return data.result();
        }
    }

    public AnalysisPage analysisData(SemanticQuery query, Scope scope) {
        return measurements.request(
                Path.ANALYSIS,
                () -> {
                    int limit = Objects.requireNonNullElse(query.limit(), limits.defaultLimit());
                    // 和完整取数一样，多取一行判断是否截断。只允许合法请求探测，额外行不进入返回值和下载。
                    boolean probe = limit > 0 && limit <= PAGE_ROWS && limit <= limits.maxLimit();
                    var compiled =
                            probe
                                    ? compile(
                                            query.withLimit(limit + 1),
                                            semantics.current(scope),
                                            scope,
                                            Math.max(limits.maxLimit(), limit + 1))
                                    : compile(query, scope);
                    var rows = new Rows(PAGE_ROWS, limit, false, Kind.ANALYSIS);
                    var result =
                            current(
                                    run(
                                            compiled,
                                            scope,
                                            versions.version(compiled.dataSource()),
                                            rows),
                                    compiled,
                                    scope);
                    return new AnalysisPage(new QueryRows(result, null), compiled.masks().keySet());
                });
    }

    /** 用追加计算列后的整页数据替换本次查询暂存的结果，使下载内容与页面一致。 */
    public void replaceRows(QueryResult result, List<Map<String, Object>> rows, Scope scope) {
        store.put(
                result.resultId(),
                new ResultStore.Stored(scope.userId(), scope.tenant(), rows, result.lineage()));
    }

    private static String cacheKey(CompiledQuery compiled, String dataVersion, Rows rows) {
        return Hashing.shortSha256(
                compiled.fingerprint()
                        + "|"
                        + compiled.warnings()
                        + "|"
                        // Row rules can name single users, which only shows in the filters
                        // of the SQL.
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
    }

    private QueryResult run(CompiledQuery compiled, Scope scope, String dataVersion, Rows rows) {
        return run(compiled, scope, dataVersion, rows, !rows.exact());
    }

    private QueryResult run(
            CompiledQuery compiled,
            Scope scope,
            String dataVersion,
            Rows rows,
            boolean persistResult) {
        Integer askedMs = compiled.query().effectiveOptions().timeoutMs();
        Duration requested = askedMs == null ? limits.timeout() : Duration.ofMillis(askedMs);
        Duration timeout =
                requested.compareTo(limits.maxTimeout()) > 0 ? limits.maxTimeout() : requested;
        int fetch = compiled.limit() + (compiled.hasTotalRow() ? 1 : 0);
        RowSet rs =
                measurements.stage(
                        Stage.EXECUTE,
                        () ->
                                executor.scoped(
                                        scope.tenant(),
                                        rows.kind(),
                                        compiled.dataSource(),
                                        compiled.sql(),
                                        compiled.params(),
                                        timeout,
                                        fetch,
                                        rows.exact()));
        List<Map<String, Object>> detail = new ArrayList<>();
        Map<String, Object> total = null;
        var time = compiled.resolvedTime();
        for (Map<String, Object> row : rs.rows()) {
            Object flag = row.get("bi_is_total");
            Map<String, Object> clean = new LinkedHashMap<>(row);
            clean.remove("bi_is_total");
            if (compiled.snapshotCutoff() != null) {
                var stamp = clean.remove(CompiledQuery.SNAPSHOT_DAY);
                if (stamp == null) {
                    continue;
                }
                time = compiled.snapshotTime(stamp, time);
            }
            compiled.masks()
                    .forEach((col, mask) -> clean.computeIfPresent(col, (k, v) -> mask.apply(v)));
            compiled.labels()
                    .forEach((col, words) ->
                            clean.computeIfPresent(
                                    col,
                                    (k, v) ->
                                            words.getOrDefault(
                                                    String.valueOf(v).strip(), v.toString())));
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
                        time,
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
        if (persistResult) {
            var stored = new ResultStore.Stored(scope.userId(), scope.tenant(), detail, lineage);
            measurements.stage(
                    Stage.STORE,
                    () -> {
                        store.put(resultId, stored);
                        return null;
                    });
        }
        List<Map<String, Object>> preview =
                detail.subList(0, Math.min(rows.shown(), detail.size()));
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
                null,
                java.time.Instant.now());
    }

    /**
     * 维度的实际取值。
     *
     * @param values 当前用户有权看到的取值
     * @param complete 是否读全；为 false 时取值过多，只能用 {@code only} 核对
     */
    public record DimensionValues(List<String> values, boolean complete) {
        public DimensionValues {
            values = List.copyOf(values);
        }
    }

    /** 单次读取的取值上限和最长等待时间。取值只用于识别名称，读不到时按未识别处理。 */
    private static final int MAX_VALUES = 5000;

    private static final Duration VALUES_TIMEOUT = Duration.ofSeconds(3);

    /**
     * 读取维度在一个数据集中的取值，按 SQL 和参数缓存，因此不同行权限的用户互不共享。
     *
     * @param only 只核对这些值是否存在；为空时读取全部取值
     * @return 无权查看、超时或查询失败时为空
     */
    public Optional<DimensionValues> values(
            String dimension,
            io.staffos.semantic.model.Dataset dataset,
            SemanticModel model,
            Scope scope,
            List<String> only) {
        return measurements.request(
                Path.VALUES,
                () ->
                        measurements
                                .stage(
                                        Stage.COMPILE,
                                        () ->
                                                compiler.values(
                                                        model,
                                                        dataset,
                                                        dimension,
                                                        scope,
                                                        only,
                                                        MAX_VALUES + 1))
                                .flatMap(q ->
                                        valueCache.get(
                                                Hashing.shortSha256(
                                                        String.join(
                                                                "|",
                                                                q.dataSource(),
                                                                versions.version(q.dataSource()),
                                                                q.sql(),
                                                                q.params().toString())),
                                                () -> read(q, scope))));
    }

    private Optional<DimensionValues> read(ValueQuery q, Scope scope) {
        try {
            RowSet rows =
                    measurements.stage(
                            Stage.VALUES,
                            () ->
                                    executor.scoped(
                                            scope.tenant(),
                                            Kind.VALUES,
                                            q.dataSource(),
                                            q.sql(),
                                            q.params(),
                                            VALUES_TIMEOUT,
                                            MAX_VALUES + 1,
                                            false));
            List<String> values =
                    rows.rows().stream()
                            .flatMap(r -> r.values().stream())
                            .filter(Objects::nonNull)
                            .map(v -> v.toString().strip())
                            .filter(v -> !v.isEmpty())
                            .distinct()
                            .toList();
            boolean complete = rows.rows().size() <= MAX_VALUES;
            return Optional.of(new DimensionValues(complete ? values : List.of(), complete));
        } catch (BiException e) {
            return Optional.empty();
        }
    }

    /** 历史结果须重新核对当前可见的域、字段与指标，尤其是只改变字段密级的发布。 */
    public boolean mayReplay(Lineage lineage, Scope scope) {
        if (lineage.datasets().size() == 1) {
            String key = lineage.datasets().getFirst();
            if (io.staffos.semantic.model.Dataset.questionFileKey(key)) {
                return !lineage.unverified()
                        && io.staffos.query.acl.PermissionEngine.fileAccess(key, scope)
                                .equals(lineage.aclFingerprint());
            }
        }
        var model = semantics.current(scope);
        if (!compiler.accessFingerprint(model, scope).equals(lineage.aclFingerprint())) {
            return false;
        }
        if (lineage.modelVersion() == model.version()) {
            return true;
        }
        if (lineage.unverified()) {
            return false;
        }
        for (String key : lineage.datasets()) {
            var ds = model.dataset(key).orElse(null);
            if (ds == null
                    || !io.staffos.semantic.service.SemanticSearch.visible(
                            model, ds.domain(), scope)) {
                return false;
            }
        }
        for (var trace : lineage.metrics()) {
            if (model.metric(trace.key())
                    .filter(m ->
                            io.staffos.semantic.service.SemanticSearch.queryable(model, m, scope))
                    .isEmpty()) {
                return false;
            }
        }
        for (var f : lineage.fields()) {
            if (f.dataset().isEmpty() || f.fieldKey().startsWith("derived:")) {
                continue;
            }
            var column =
                    model.dataset(f.dataset()).flatMap(ds -> ds.field(f.fieldKey())).orElse(null);
            if (column == null || column.sensitivity() > scope.clearance() && !f.masked()) {
                return false;
            }
            if (column.dimension() != null
                    && model.dimension(column.dimension())
                            .filter(d ->
                                    io.staffos.semantic.service.SemanticSearch.visible(
                                            model, d.domain(), scope))
                            .isEmpty()) {
                return false;
            }
        }
        return true;
    }

    public String currentDataVersion(String source) {
        return versions.version(source);
    }

    public String accessFingerprint(Scope scope) {
        return compiler.accessFingerprint(semantics.current(scope), scope);
    }

    /** Full rows of a stored result, checked against the caller. */
    public ResultStore.Stored result(String resultId, Scope scope) {
        return store.get(resultId, scope);
    }

    /** 供之后单独读取或下载。本人权限变化（包括临时权限到期）后，之前查出的行不再给出。 */
    public ResultStore.Stored stored(String resultId, Scope scope) {
        ResultStore.Stored s = store.get(resultId, scope);
        if (s.owner().equals(scope.userId()) && !mayReplay(s.lineage(), scope)) {
            throw new BiException(ErrorCode.PERMISSION_DENIED, "数据权限在查询后有调整，请重新查询");
        }
        return s;
    }
}
