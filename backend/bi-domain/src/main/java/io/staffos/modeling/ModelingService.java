package io.staffos.modeling;

import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.common.Scope;
import io.staffos.common.mask.MaskPattern;
import io.staffos.datasource.DataSourceRecord;
import io.staffos.datasource.DataSourceService;
import io.staffos.datasource.DataSourceType;
import io.staffos.datasource.JoinCheck;
import io.staffos.datasource.TableMeta;
import io.staffos.datasource.TablePreview;
import io.staffos.datasource.ValueCount;
import io.staffos.modeling.DatasetSpec.DimensionSpec;
import io.staffos.modeling.DatasetSpec.FieldSpec;
import io.staffos.modeling.DatasetSpec.JoinSpec;
import io.staffos.modeling.DatasetSpec.KeyPair;
import io.staffos.modeling.DatasetSpec.MetricSpec;
import io.staffos.query.QueryService;
import io.staffos.query.acl.PermissionEngine;
import io.staffos.query.protocol.SemanticQuery;
import io.staffos.query.protocol.TimeSpec;
import io.staffos.query.result.QueryResult;
import io.staffos.semantic.model.Dataset;
import io.staffos.semantic.model.Dataset.DatasetField;
import io.staffos.semantic.model.Enums.JoinType;
import io.staffos.semantic.model.Enums.SemanticType;
import io.staffos.semantic.model.SemanticModel;
import io.staffos.semantic.service.SemanticModelException;
import io.staffos.semantic.service.SemanticModelValidator;
import io.staffos.semantic.service.SemanticRepository;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import org.springframework.transaction.annotation.Transactional;

/**
 * Creates, edits, checks and publishes datasets. Drafts live in the {@link DatasetStore};
 * publishing compiles a draft into the semantic layer in one atomic snapshot update, so questions
 * use it at once. Datasets defined in YAML are listed and shown read-only.
 */
public class ModelingService {
    private static final System.Logger LOG = System.getLogger(ModelingService.class.getName());
    private static final Pattern KEY = Pattern.compile("[a-z][a-z0-9_]{1,39}");
    private static final int MAX_VALUES = 200;

    private final DatasetStore store;
    private final DataSourceService dataSources;
    private final SemanticRepository semantics;
    private final QueryService queries;
    private final PermissionEngine permissions;
    private final Clock clock;
    private final CalcFieldService calcValues;

    /** A service whose previews apply only the model's global row policies. */
    public ModelingService(
            DatasetStore store,
            DataSourceService dataSources,
            SemanticRepository semantics,
            QueryService queries,
            Clock clock) {
        this(store, dataSources, semantics, queries, new PermissionEngine(), clock);
    }

    /**
     * A service whose previews apply the given permission engine, the one queries use.
     *
     * @param permissions the permission engine
     */
    public ModelingService(
            DatasetStore store,
            DataSourceService dataSources,
            SemanticRepository semantics,
            QueryService queries,
            PermissionEngine permissions,
            Clock clock) {
        this.store = store;
        this.dataSources = dataSources;
        this.semantics = semantics;
        this.queries = queries;
        this.permissions = permissions;
        this.clock = clock;
        this.calcValues = new CalcFieldService(this, dataSources);
    }

    /** Checks and previews for calculated and group fields. */
    public CalcFieldService calculated() {
        return calcValues;
    }

    // ---------------------------------------------------------------- reading

    /** 数据集列表项，代码管理的数据集仅供查看。 */
    public record Summary(
            String key,
            String name,
            String domain,
            String dataSource,
            String baseTable,
            String status,
            int fields,
            int metrics,
            String updatedBy,
            @Nullable Instant updatedAt) {}

    /** Stored datasets of a tenant and the datasets defined in YAML. */
    public List<Summary> list(String tenant) {
        List<Summary> out = new ArrayList<>();
        Set<String> stored = new HashSet<>();
        for (DatasetRecord r : store.list(tenant)) {
            stored.add(r.key());
            DatasetSpec d = r.draft();
            out.add(
                    new Summary(
                            r.key(),
                            d.name(),
                            d.domain(),
                            d.dataSource(),
                            d.base().customSql() ? "自定义 SQL" : d.base().table(),
                            r.status().name(),
                            (int) d.fields().stream().filter(f -> !f.hidden()).count(),
                            d.metrics().size(),
                            r.updatedBy(),
                            r.updatedAt()));
        }
        for (Dataset ds : semantics.forTenant(tenant).datasets()) {
            if (stored.contains(ds.key()) || store.find(ds.key()).isPresent()) {
                continue;
            }
            DatasetSpec d = CodeManaged.draft(semantics.forTenant(tenant), ds);
            out.add(
                    new Summary(
                            ds.key(),
                            ds.name(),
                            ds.domain(),
                            ds.dataSource(),
                            ds.baseLabel(),
                            "CODE",
                            ds.fields().size(),
                            d.metrics().size(),
                            "",
                            null));
        }
        out.sort(Comparator.comparing(Summary::name));
        return out;
    }

    /** 编辑器视图包含草稿、发布历史摘要和行权限，不返回查询结果。 */
    public record View(
            DatasetSpec draft,
            String status,
            boolean readOnly,
            long version,
            int publishedVersion,
            @Nullable Instant publishedAt,
            @Nullable String publishedBy,
            @Nullable String lastError,
            List<String> publishedMetrics,
            Map<String, String> rowPolicies) {}

    public View get(String tenant, String key) {
        SemanticModel model = semantics.forTenant(tenant);
        Map<String, String> policies = new LinkedHashMap<>();
        model.rowPolicies().forEach(p -> policies.put(p.dimension(), p.attribute()));
        Optional<DatasetRecord> r = find(tenant, key);
        if (r.isPresent()) {
            DatasetRecord rec = r.get();
            DatasetSpec published = rec.published();
            List<String> fixed =
                    published == null
                            ? List.of()
                            : published.metrics().stream().map(MetricSpec::key).toList();
            return new View(
                    rec.draft(),
                    rec.status().name(),
                    false,
                    rec.version(),
                    rec.publishedVersion(),
                    rec.publishedAt(),
                    rec.publishedBy(),
                    rec.lastError(),
                    fixed,
                    policies);
        }
        Dataset ds =
                model.dataset(key)
                        .orElseThrow(
                                () -> new BiException(ErrorCode.NOT_FOUND, "数据集 " + key + " 不存在"));
        DatasetSpec spec = CodeManaged.draft(model, ds);
        return new View(
                spec,
                "CODE",
                true,
                0,
                0,
                null,
                null,
                null,
                spec.metrics().stream().map(MetricSpec::key).toList(),
                policies);
    }

    /** Keys of drafts and published datasets that use a data source. */
    public List<DatasetRecord> usingDataSource(String dataSource) {
        return store.list(DataSourceRecord.ALL_TENANTS).stream()
                .filter(r -> r.draft().dataSource().equals(dataSource))
                .toList();
    }

    // ---------------------------------------------------------------- creating and saving

    /**
     * What the create form asks for. Provide either {@code table} (physical table) or {@code sql}
     * (read-only SELECT query).
     *
     * @param key dataset key
     * @param name display name
     * @param description description
     * @param domain domain key
     * @param dataSource data source key
     * @param table base table name (when creating from a table)
     * @param sql custom SELECT SQL (when creating from SQL)
     */
    public record CreateRequest(
            String key,
            String name,
            @Nullable String description,
            String domain,
            String dataSource,
            @Nullable String table,
            @Nullable String sql) {
        /** Creates a request backed by a physical table. */
        public CreateRequest(
                String key,
                String name,
                @Nullable String description,
                String domain,
                String dataSource,
                String table) {
            this(key, name, description, domain, dataSource, table, null);
        }
    }

    /** Checks a custom SQL query against {@code dataSource} and returns inferred columns and rows. */
    public SqlDatasets.SqlCheckResult checkSql(String tenant, String dataSource, String sql) {
        DataSourceRecord source = dataSources.get(tenant, dataSource);
        return SqlDatasets.check(
                dataSources,
                semantics.forTenant(tenant),
                tenant,
                source,
                SqlDatasets.modelable(source),
                sql);
    }

    /** Creates a draft over one table or a custom SQL query, inferring fields from its columns. */
    @Transactional
    public DatasetRecord create(String tenant, String user, CreateRequest req) {
        if (req.key() == null || !KEY.matcher(req.key()).matches()) {
            throw invalid("key", "标识只能使用小写字母、数字和下划线，以字母开头，2–40 个字符");
        }
        if (req.name() == null || req.name().isBlank() || req.name().length() > 64) {
            throw invalid("name", "显示名称不能为空，最多 64 个字符");
        }
        SemanticModel model = semantics.forTenant(tenant);
        if (store.find(req.key()).isPresent()
                || model.unfiltered().dataset(req.key()).isPresent()) {
            throw invalid("key", "标识 " + req.key() + " 已被使用");
        }
        if (model.domain(req.domain()).isEmpty()) {
            throw invalid("domain", "业务域 " + req.domain() + " 不存在");
        }
        DataSourceRecord source = dataSources.get(tenant, req.dataSource());
        DataSourceType type = SqlDatasets.modelable(source);
        SqlDatasets.ResolvedBase resolved =
                SqlDatasets.resolveCreateBase(dataSources, tenant, source, type, req);
        FieldInference.Result inferred =
                FieldInference.infer(
                        resolved.meta(),
                        type,
                        "f",
                        Set.of(),
                        Set.of(),
                        model,
                        List.of(),
                        req.key(),
                        new FieldInference.Lookup("", "", source.key(), req.domain(), false));
        String asked = req.description();
        String description = asked == null ? "" : asked.strip();
        DatasetSpec spec =
                new DatasetSpec(
                        req.key(),
                        req.name().strip(),
                        description,
                        req.domain(),
                        source.key(),
                        "",
                        "",
                        resolved.ref(),
                        List.of(),
                        type == DataSourceType.FILE
                                        && inferred.fields().stream()
                                                        .filter(f -> f.role() == SemanticType.TIME)
                                                        .count()
                                                > 1
                                ? null
                                : FieldInference.timeField(inferred.fields()),
                        inferred.fields(),
                        inferred.dimensions(),
                        List.of(),
                        List.of(),
                        List.of());
        var initial = DatasetRecord.initial(tenant, user, spec, clock.instant());
        store.insert(initial);
        return initial;
    }

    /** 只返回标识是否可分配，不透露已有记录的名称、租户或状态。 */
    boolean availableForPlan(Scope scope, String key) {
        return store.find(key).isEmpty()
                && semantics.current(scope).unfiltered().dataset(key).isEmpty();
    }

    /** 多表计划在服务端重新推导并完成校验后，直接写入最终草稿。 */
    DatasetRecord insertReviewed(Scope scope, DatasetSpec spec, Runnable beforeSave) {
        if (!availableForPlan(scope, spec.key())) {
            throw new BiException(ErrorCode.CONFLICT, "该草稿标识已占用，请重新分析");
        }
        beforeSave.run();
        var initial = DatasetRecord.initial(scope.tenant(), scope.userId(), spec, clock.instant());
        store.insertPlanned(initial);
        return initial;
    }

    /** Saves a draft; physical base tables are immutable, while SQL bases may evolve safely. */
    @Transactional
    public DatasetRecord save(
            String tenant, String user, String key, DatasetSpec draft, long version) {
        DatasetRecord r = editable(tenant, key);
        SqlDatasets.checkBaseOnSave(dataSources, tenant, r, draft);
        if (r.version() != version) {
            throw conflict(r);
        }
        DatasetRecord next = r.withDraft(draft, user, clock.instant());
        if (!store.update(next)) {
            throw conflict(store.find(key).orElse(r));
        }
        return store.find(key).orElseThrow();
    }

    // ---------------------------------------------------------------- modeling helpers

    /**
     * A proposed lookup join.
     *
     * @param join the join with suggested keys (may have none when nothing matched)
     * @param fields fields for the lookup table's columns
     * @param dimensions new dimensions those fields bind to
     * @param skipped columns the platform cannot use
     */
    public record JoinSuggestion(
            JoinSpec join,
            List<FieldSpec> fields,
            List<DimensionSpec> dimensions,
            List<String> skipped) {}

    /** Suggests keys and fields for adding {@code table} to the (unsaved) draft. */
    public JoinSuggestion suggestJoin(String tenant, String key, DatasetSpec draft, String table) {
        return suggestJoin(tenant, key, draft, table, JoinType.LEFT, List.of());
    }

    /**
     * 按给定的关联列生成关联和字段。
     *
     * @param given 关联列，按不区分大小写的列名对应到已同步的列；为空时自动推荐
     */
    public JoinSuggestion suggestJoin(
            String tenant,
            String key,
            DatasetSpec draft,
            String table,
            JoinType joinType,
            List<KeyPair> given) {
        return JoinDrafts.suggest(
                dataSources,
                sourceOf(tenant, key, draft),
                semantics.forTenant(tenant),
                tenant,
                draft,
                table,
                joinType,
                given);
    }

    public AutoModeler automatic(Scope scope, String key, DatasetSpec draft, long version) {
        var r = editable(scope.tenant(), key);
        if (r.version() != version) {
            throw conflict(r);
        }
        var source = sourceOf(scope.tenant(), key, draft);
        return AutoModeler.open(
                scope, r, draft, source, dataSources, semantics.current(scope), store);
    }

    public GrainReview publishedGrain(Scope scope, Dataset dataset) {
        return GrainReview.resolve(
                scope, dataset, find(scope.tenant(), dataset.key()), dataSources);
    }

    /** 按问题里提到的字段推荐还没有采用的关联，见 {@link RelationHints}。 */
    public List<RelationHints.Hint> relationHints(Scope scope, List<String> datasets, String text) {
        return new RelationHints(dataSources, store, semantics).find(scope, datasets, text);
    }

    /** 关联检查始终基于当前源数据。 */
    public JoinCheck checkJoin(String tenant, String key, DatasetSpec draft, JoinSpec join) {
        DataSourceRecord source = sourceOf(tenant, key, draft);
        if (join.keys().isEmpty()) {
            throw invalid("keys", "请至少设置一对关联键");
        }
        if (join.evidence() != null) {
            if (draft.base().customSql()) {
                throw invalid("base", "自定义 SQL 不能复用自动关联");
            }
            return new AutoModeler(
                            tenant, draft, dataSources, source, semantics.forTenant(tenant), store)
                    .verify(join);
        }
        return SqlDatasets.checkJoin(dataSources, tenant, source, draft, join);
    }

    /**
     * Values of a dimension field.
     *
     * @param values up to 200 values, most frequent first
     * @param truncated the column has more values than were collected
     */
    public record CollectedValues(List<ValueCount> values, boolean truncated) {}

    public CollectedValues collectValues(
            String tenant, String key, DatasetSpec draft, String field, Scope scope) {
        FieldSpec f =
                draft.field(field)
                        .orElseThrow(
                                () -> new BiException(ErrorCode.NOT_FOUND, "字段 " + field + " 不存在"));
        List<ValueCount> values = calcValues.distinct(tenant, key, draft, f, MAX_VALUES + 1, scope);
        boolean truncated = values.size() > MAX_VALUES;
        return new CollectedValues(truncated ? values.subList(0, MAX_VALUES) : values, truncated);
    }

    /** The first rows of the (unsaved) draft, with hidden fields left out and policies applied. */
    public TablePreview preview(String tenant, String key, DatasetSpec draft, Scope scope) {
        DataSourceRecord source = sourceOf(tenant, key, draft);
        DataSourceType type = SqlDatasets.modelable(source);
        TableMeta sqlBase = SqlDatasets.inspectBase(dataSources, tenant, source, draft);
        List<TableMeta> tables = dataSources.tables(tenant, source.key());
        List<Issue> structural =
                SpecValidator.validate(
                                draft, null, semantics.forTenant(tenant), type, tables, sqlBase)
                        .stream()
                        .filter(i ->
                                i.blocking()
                                        && (i.target().startsWith("join:")
                                                || i.target().startsWith("field:")
                                                || i.target().equals(SegmentChecks.TARGET)))
                        .toList();
        if (!structural.isEmpty()) {
            throw issues("草稿中有错误，修正后才能预览", structural);
        }
        Dataset ds = SpecCompiler.dataset(draft, SpecCompiler.dialect(type));
        List<DatasetField> shown =
                ds.fields().stream()
                        .filter(f -> !draft.field(f.key()).orElseThrow().hidden())
                        .toList();
        return rows(tenant, source.key(), ds, shown, scope);
    }

    /**
     * The first rows of a published dataset as one user may see them: the model's global row policies
     * and the dataset's row rules apply, fields above the user's clearance are masked (in full when
     * the dataset does not say how).
     *
     * @param tenant tenant id
     * @param key dataset key in the current semantic model
     * @param scope the user
     * @return the rows
     */
    public TablePreview rows(String tenant, String key, Scope scope) {
        Dataset ds =
                semantics
                        .current(scope)
                        .dataset(key)
                        .orElseThrow(
                                () -> new BiException(ErrorCode.NOT_FOUND, "数据集 " + key + " 不存在"));
        return rows(tenant, ds.dataSource(), ds, ds.fields(), scope);
    }

    private TablePreview rows(
            String tenant, String source, Dataset ds, List<DatasetField> shown, Scope scope) {
        Map<String, MaskPattern> masks = permissions.masks(ds, scope);
        Map<String, MaskPattern> masked = new HashMap<>();
        for (DatasetField f : shown) {
            if (f.sensitivity() > scope.clearance()) {
                masked.put(f.key(), masks.getOrDefault(f.key(), MaskPattern.FULL));
            }
        }
        List<Object> filter = new ArrayList<>();
        String where = rowFilter(ds, scope, filter);
        String dialect = SpecCompiler.dialect(dataSources.get(tenant, source).type());
        RowSql.Preview sql = RowSql.preview(ds, shown, where, filter, dialect);
        return dataSources.select(tenant, source, sql.text(), sql.params(), masked);
    }

    /** Computes one metric of the (unsaved) draft by day for the last 7 days. */
    public QueryResult trial(
            String tenant, String key, DatasetSpec draft, String metric, Scope scope) {
        DataSourceRecord source = sourceOf(tenant, key, draft);
        DataSourceType type = SqlDatasets.modelable(source);
        MetricSpec m =
                draft.metric(metric)
                        .orElseThrow(() ->
                                new BiException(ErrorCode.NOT_FOUND, "指标 " + metric + " 不存在"));
        List<TableMeta> tables = dataSources.tables(tenant, source.key());
        Optional<DatasetRecord> rec = find(tenant, key);
        DatasetSpec previous = rec.map(DatasetRecord::published).orElse(null);
        TableMeta sqlBase = SqlDatasets.inspectBase(dataSources, tenant, source, draft);
        List<Issue> blocking =
                SpecValidator.validate(
                                draft, previous, semantics.current(scope), type, tables, sqlBase)
                        .stream()
                        .filter(Issue::blocking)
                        .filter(i ->
                                i.target().equals("metric:" + m.key())
                                        || i.target().startsWith("field:")
                                        || i.target().startsWith("join:")
                                        || i.target().equals(SegmentChecks.TARGET)
                                        || i.target().equals("dataset"))
                        .toList();
        if (!blocking.isEmpty()) {
            throw issues("草稿中有错误，修正后才能试算", blocking);
        }
        SemanticModel candidate =
                SpecCompiler.candidate(
                        semantics.current(scope),
                        draft,
                        previous,
                        type,
                        tables,
                        tenant,
                        scope.userId(),
                        clock);
        SemanticQuery q =
                new SemanticQuery(
                        SemanticQuery.VERSION,
                        draft.key(),
                        List.of(SemanticQuery.MetricRef.of(m.key())),
                        List.of(),
                        List.of(),
                        null,
                        null,
                        new TimeSpec(
                                null,
                                "day",
                                TimeSpec.TimeRange.relative("last_n_days", 7),
                                List.of(),
                                null,
                                null),
                        List.of(),
                        100,
                        null);
        return queries.execute(q, candidate, scope);
    }

    // ---------------------------------------------------------------- validating and publishing

    /**
     * Everything the publish dialog shows.
     *
     * @param issues errors (block publishing) and warnings
     * @param joinChecks per join alias, the check against the data
     * @param changes what differs from the published version, in words
     * @param questions questions to try once published
     */
    public record Validation(
            List<Issue> issues,
            Map<String, JoinCheck> joinChecks,
            List<String> changes,
            List<String> questions) {
        public boolean publishable() {
            return issues.stream().noneMatch(Issue::blocking);
        }
    }

    /** Validates the stored draft (or a given unsaved one) for publishing. */
    public Validation validate(String tenant, String key, @Nullable DatasetSpec unsaved) {
        return review(tenant, key, unsaved).validation();
    }

    private record Reviewed(DatasetSpec draft, Validation validation) {}

    private Reviewed review(String tenant, String key, @Nullable DatasetSpec unsaved) {
        DatasetRecord r = editable(tenant, key);
        DatasetSpec original = unsaved == null ? r.draft() : unsaved;
        DataSourceRecord source = sourceOf(tenant, key, original);
        DataSourceType type = SqlDatasets.modelable(source);
        List<TableMeta> tables = dataSources.tables(tenant, source.key());
        List<Issue> issues = new ArrayList<>();
        DatasetSpec draft =
                SharedDimensions.align(
                        store, r, original, semantics.forTenant(tenant), source, tables, issues);
        TableMeta sqlBase =
                SqlDatasets.inspectForValidation(dataSources, tenant, source, draft, issues);
        issues.addAll(
                SpecValidator.validate(
                        draft, r.published(), semantics.forTenant(tenant), type, tables, sqlBase));
        MeasureChecks.validate(dataSources, source, draft, r.published(), tables, issues);
        if (store.fromPlan(key)
                && issues.stream().noneMatch(Issue::blocking)
                && !PlanRowPolicies.covered(semantics.forTenant(tenant), draft)) {
            issues.add(Issue.error("dataset", PlanRowPolicies.NOTICE));
        }
        FileGrain.validate(source, draft, r.published(), issues);
        Map<String, JoinCheck> checks = new LinkedHashMap<>();
        boolean structural =
                issues.stream().anyMatch(i -> i.blocking() && i.target().startsWith("join:"));
        if (!structural) {
            for (JoinSpec j : draft.joins()) {
                JoinCheck c = checkJoin(tenant, key, draft, j);
                checks.put(j.alias(), c);
                PublishChecks.joinIssues(j, c, issues);
                SegmentChecks.joins(dataSources, tenant, source, draft, j, issues);
            }
        }
        if (issues.stream().noneMatch(Issue::blocking)) {
            try {
                new SemanticModelValidator()
                        .validate(
                                SpecCompiler.candidate(
                                        semantics.forTenant(tenant),
                                        draft,
                                        r.published(),
                                        type,
                                        tables,
                                        r.tenant(),
                                        "validator",
                                        clock));
            } catch (SemanticModelException e) {
                e.problems().forEach(p -> issues.add(Issue.error("dataset", "语义层校验：" + p)));
            }
        }
        return new Reviewed(
                draft,
                new Validation(
                        issues,
                        checks,
                        Changes.between(r.published(), draft),
                        PublishChecks.questions(draft)));
    }

    /** 发布结果与通过的校验。 */
    public record Published(DatasetRecord record, long modelVersion, Validation validation) {}

    /** Publishes the stored draft if it validates; questions use it immediately. */
    @Transactional
    public Published publish(String tenant, String user, String key, long version) {
        DatasetRecord r = editable(tenant, key);
        if (r.version() != version) {
            throw conflict(r);
        }
        var reviewed = review(tenant, key, null);
        Validation v = reviewed.validation();
        if (!v.publishable()) {
            throw issues("还有问题没有解决，不能发布", v.issues().stream().filter(Issue::blocking).toList());
        }
        DataSourceRecord source = dataSources.get(tenant, r.draft().dataSource());
        SqlDatasets.modelable(source);
        List<TableMeta> tables = dataSources.tables(tenant, source.key());
        DatasetSpec checked =
                GrainReview.publication(
                        tenant,
                        source,
                        tables,
                        reviewed.draft(),
                        v,
                        dataSources,
                        semantics.forTenant(tenant));
        if (r.draft().grainEvidence() != null
                && checked.grainEvidence() == null
                && checked.dimensions().size() < r.draft().dimensions().size()) {
            throw new BiException(ErrorCode.CONFLICT, "共同实体依赖的行身份已变化，请重新核对关联后再发布");
        }
        LocalDate today = LocalDate.now(clock);
        SemanticModel published;
        try {
            published =
                    semantics.update(b ->
                            SpecCompiler.publish(
                                    b,
                                    semantics.current(),
                                    checked,
                                    r.published(),
                                    source,
                                    tables,
                                    r.tenant(),
                                    user,
                                    today));
        } catch (SemanticModelException e) {
            // The tenant's own view passed, so what fails belongs to another tenant and is not
            // named.
            LOG.log(
                    System.Logger.Level.WARNING,
                    "Dataset " + key + " not published: " + e.getMessage());
            throw issues(
                    "语义层校验没有通过", List.of(Issue.error("dataset", "与其他租户已发布的内容冲突，请更换标识或联系平台管理员")));
        }
        DatasetRecord next = r.withPublished(checked, user, clock.instant());
        if (!store.update(next)) {
            throw conflict(store.find(key).orElse(r));
        }
        return new Published(store.find(key).orElseThrow(), published.version(), v);
    }

    /** Deletes a dataset, removing it from the semantic layer when it was published. */
    @Transactional
    public void delete(String tenant, String key) {
        DatasetRecord r = editable(tenant, key);
        DatasetSpec published = r.published();
        if (published != null && r.status() != DatasetRecord.Status.FAILED) {
            SemanticModel model = semantics.current();
            List<Issue> blocking = SpecValidator.removals(null, published, model.forTenant(tenant));
            if (!blocking.isEmpty()) {
                throw issues("数据集正在被使用，不能删除", blocking);
            }
            semantics.update(b -> {
                SpecCompiler.remove(b, model, published, null);
                return b;
            });
        }
        store.delete(key);
    }

    /**
     * Applies every published dataset to the semantic layer, oldest publish first. Called once at
     * startup after the YAML model is loaded. A dataset that no longer applies (its table changed,
     * the YAML model now defines a clashing key) is marked failed; the others still load.
     */
    public void loadPublished() {
        var records = SharedDimensions.inDependencyOrder(store.list(DataSourceRecord.ALL_TENANTS));
        for (DatasetRecord r : records) {
            DatasetSpec spec = r.published();
            if (spec == null) {
                continue;
            }
            String error = null;
            try {
                DataSourceRecord source = dataSources.get(r.tenant(), spec.dataSource());
                SqlDatasets.modelable(source);
                List<TableMeta> tables = dataSources.tables(r.tenant(), source.key());
                LocalDate day =
                        r.publishedAt() == null
                                ? LocalDate.now(clock)
                                : LocalDate.ofInstant(r.publishedAt(), clock.getZone());
                semantics.update(b ->
                        SpecCompiler.publish(
                                b,
                                semantics.current(),
                                spec,
                                null,
                                source,
                                tables,
                                r.tenant(),
                                String.valueOf(r.publishedBy()),
                                day));
            } catch (RuntimeException e) {
                error = e.getMessage();
                LOG.log(
                        System.Logger.Level.WARNING,
                        "Published dataset " + r.key() + " could not be loaded: " + error);
            }
            if (error != null || r.status() == DatasetRecord.Status.FAILED) {
                DatasetRecord next = r.withLoadResult(error);
                if (!store.update(next)) {
                    LOG.log(
                            System.Logger.Level.WARNING,
                            "Could not record load result of dataset " + r.key());
                }
            }
        }
    }

    // ---------------------------------------------------------------- internals

    /** 仅使用已保存草稿和已同步表结构构造待评审快照，不执行查询或发布。 */
    public SemanticModel impactCandidate(
            Scope scope, SemanticModel current, String key, long version) {
        DatasetRecord r = editable(scope.tenant(), key);
        if (version != r.version()) {
            throw conflict(r);
        }
        var source = sourceOf(scope.tenant(), key, r.draft());
        var type = SqlDatasets.modelable(source);
        var tables = dataSources.tables(scope.tenant(), r.draft().dataSource());
        var spec =
                SharedDimensions.align(
                        store,
                        r,
                        r.draft(),
                        current.forTenant(scope.tenant()),
                        source,
                        tables,
                        new ArrayList<>());
        return SpecCompiler.candidate(
                current, spec, r.published(), type, tables, r.tenant(), scope.userId(), clock);
    }

    /** 草稿中的分段底表尚未通过校验时，不得读取数据。 */
    void requireSegments(String tenant, DatasetSpec draft, DataSourceRecord source) {
        SegmentChecks.require(
                draft,
                semantics.forTenant(tenant),
                SqlDatasets.modelable(source),
                dataSources.tables(tenant, source.key()));
    }

    String rowFilter(Dataset ds, Scope scope, List<Object> params) {
        return RowSql.where(permissions.rowFilters(semantics.current(scope), ds, scope), params);
    }

    Optional<DatasetRecord> find(String tenant, String key) {
        return store.find(key)
                .filter(r ->
                        r.tenant().equals(tenant)
                                || DataSourceRecord.ALL_TENANTS.equals(tenant)
                                || DataSourceRecord.ALL_TENANTS.equals(r.tenant()));
    }

    private DatasetRecord editable(String tenant, String key) {
        Optional<DatasetRecord> r = find(tenant, key);
        if (r.isPresent()) {
            return r.get();
        }
        if (semantics.forTenant(tenant).dataset(key).isPresent()) {
            throw new BiException(
                    ErrorCode.PERMISSION_DENIED, "数据集 " + key + " 由代码管理，只能查看；修改请提交 YAML 变更");
        }
        throw new BiException(ErrorCode.NOT_FOUND, "数据集 " + key + " 不存在");
    }

    DataSourceRecord sourceOf(String tenant, String key, DatasetSpec draft) {
        DatasetRecord r = editable(tenant, key);
        SqlDatasets.checkSourceCompatible(r.draft(), draft);
        return dataSources.get(tenant, draft.dataSource());
    }

    private static BiException conflict(DatasetRecord current) {
        return new BiException(
                ErrorCode.CONFLICT,
                "数据集已被其他人修改，请刷新后重试",
                Map.of("currentVersion", current.version()));
    }

    private static BiException invalid(String field, String message) {
        return new BiException(ErrorCode.INVALID_REQUEST, message, Map.of("field", field));
    }

    private static BiException issues(String message, List<Issue> issues) {
        return new BiException(ErrorCode.INVALID_REQUEST, message, Map.of("issues", issues));
    }
}
