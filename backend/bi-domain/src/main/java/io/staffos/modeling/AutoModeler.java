package io.staffos.modeling;

import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.common.Hashing;
import io.staffos.common.Scope;
import io.staffos.datasource.DataSourceRecord;
import io.staffos.datasource.DataSourceService;
import io.staffos.datasource.DataSourceType;
import io.staffos.datasource.JoinCheck;
import io.staffos.datasource.TableMeta;
import io.staffos.datasource.jdbc.KeyMetadata;
import io.staffos.modeling.DatasetSpec.DimensionSpec;
import io.staffos.modeling.DatasetSpec.FieldSpec;
import io.staffos.modeling.DatasetSpec.JoinSpec;
import io.staffos.modeling.DatasetSpec.KeyPair;
import io.staffos.modeling.DatasetSpec.MetricSpec;
import io.staffos.semantic.model.Enums.JoinType;
import io.staffos.semantic.model.Enums.SemanticType;
import io.staffos.semantic.model.SemanticModel;
import io.staffos.semantic.service.SemanticSearch;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;

/** 对当前草稿生成只读建议。采用时从服务端重新计算，只允许选择本次有效的条目。 */
public final class AutoModeler {
    public record BusinessField(
            String key,
            String name,
            SemanticType role,
            @Nullable String dimension,
            String reason,
            boolean protectedField,
            boolean rename,
            String dataType,
            boolean nullable,
            int primaryPosition) {}

    public record Relation(
            String id,
            String table,
            String role,
            List<KeyPair> keys,
            String basis,
            String status,
            String reason,
            boolean completed,
            boolean unique,
            long sampled,
            long matched,
            long nullRows,
            long elapsedMs,
            String evidence) {}

    public record Advice(
            String signature,
            String kind,
            String grain,
            String grainBasis,
            @Nullable String timeField,
            @Nullable Instant syncedAt,
            List<BusinessField> fields,
            List<MetricSpec> metrics,
            List<Relation> relations,
            List<String> warnings) {}

    public record Adoption(
            long version, DatasetSpec draft, String signature, List<String> choices) {}

    private final String tenant;
    private final DatasetSpec draft;
    private final DataSourceService sources;
    private final DataSourceRecord source;
    private final SemanticModel model;
    private final TableMeta base;
    private final KeyMetadata keys;
    private final List<TableMeta> tables;
    private final List<DatasetSpec> published;
    private final Runnable checkpoint;

    /** 只分析已授权的这一份事实和候选维表，不借用范围外的模型或调用单表建档入口。 */
    AutoModeler(
            Scope scope,
            DatasetSpec draft,
            DataSourceService sources,
            DataSourceRecord source,
            TableMeta base,
            List<TableMeta> dimensions,
            Runnable checkpoint) {
        this.tenant = scope.tenant();
        this.draft = draft;
        this.sources = sources;
        this.source = source;
        this.model = SemanticModel.builder().build();
        this.base = base;
        this.tables = List.copyOf(dimensions);
        this.checkpoint = checkpoint;
        this.published = List.of();
        checkpoint.run();
        this.keys =
                source.type() == DataSourceType.FILE
                        ? KeyMetadata.unknown()
                        : sources.keys(tenant, source.key(), base);
        checkpoint.run();
    }

    AutoModeler(
            String tenant,
            DatasetSpec draft,
            DataSourceService sources,
            DataSourceRecord source,
            SemanticModel model,
            DatasetStore store) {
        this.checkpoint = () -> {};
        this.tenant = tenant;
        this.draft = draft;
        this.sources = sources;
        this.source = source;
        this.model = model;
        this.tables = sources.tables(tenant, source.key());
        this.base = SqlDatasets.synced(sources, tenant, source, draft.base().table());
        this.keys =
                source.type() == DataSourceType.FILE
                        ? KeyMetadata.unknown()
                        : sources.keys(tenant, source.key(), base);
        this.published =
                store.list(tenant).stream()
                        .filter(r -> tenant.equals(r.tenant()) || "*".equals(r.tenant()))
                        .filter(r -> !r.key().equals(draft.key()))
                        .map(DatasetRecord::published)
                        .filter(Objects::nonNull)
                        .toList();
    }

    private RelationFinder finder() {
        return new RelationFinder(tenant, sources, source, draft, base, keys, tables, published);
    }

    /** 尚未采用、但结构上可以关联的维表。 */
    List<TableMeta> unusedLookups() {
        return finder().unused();
    }

    static AutoModeler open(
            Scope scope,
            DatasetRecord stored,
            DatasetSpec draft,
            DataSourceRecord source,
            DataSourceService sources,
            SemanticModel model,
            DatasetStore store) {
        if (!scope.isAdmin() && !scope.hasRole(Scope.DATA_STEWARD)
                || !SemanticSearch.visible(model, draft.domain(), scope)
                || !draft.domain().equals(stored.draft().domain())) {
            throw new BiException(ErrorCode.PERMISSION_DENIED, "请在可管理的业务域中使用自动建模");
        }
        if (!stored.key().equals(draft.key()) || draft.base().customSql()) {
            throw new BiException(ErrorCode.INVALID_REQUEST, "请选择当前数据集的物理主表");
        }
        SqlDatasets.modelable(source);
        return new AutoModeler(scope.tenant(), draft, sources, source, model, store);
    }

    private record Analysis(Advice plan, List<String> primary, boolean complete) {}

    public Advice preview(Scope scope, long version) {
        return analyze(scope, version).plan();
    }

    private Analysis analyze(Scope scope, long version) {
        var warnings = new ArrayList<String>();
        var fields = ModelConcepts.describe(draft, base, model, keys.primary());
        ModelConcepts.drift(draft, base, warnings);
        var kind = ModelConcepts.kind(base, fields);
        List<Relation> relations = List.of();
        boolean complete = true;
        boolean file = source.type() == DataSourceType.FILE;
        List<String> primary = keys.primary();
        if (file) {
            if (ModelEvidence.snapshot(draft, fields)) {
                kind = TableKind.SNAPSHOT;
                warnings.add("待核实：请确认快照日期和业务对象。存量不能将多个日期直接相加。");
            }
            warnings.add("文件与外部快照不推断表关联。请核对一行代表什么、指标单位和计算方式，再选择建议。");
            primary =
                    FileGrain.check(
                            scope.clearance(), draft, sources, source, base, kind, warnings);
            fields = FileGrain.suggestRole(draft, fields, primary);
        } else {
            var scan = finder().find(warnings, checkpoint);
            complete = scan.complete();
            relations = scan.relations();
        }
        String grain = suggestGrain(scope, fields, primary, file, warnings);
        String basis =
                primary.isEmpty()
                        ? file ? "当前批次没有足够的行粒度证据，请核对后手工填写。" : "根据可见标识、维度与时间字段推测，请核实"
                        : file ? "当前文件整批编号非空且唯一，业务对象仍需确认" : "按主键顺序识别";
        String time = suggestTime(fields, scope, warnings);
        var lastSync = source.lastSync();
        if (lastSync != null && lastSync.truncated()) {
            warnings.add("元数据同步已截断，只分析已同步的表。");
        }
        if (!draft.grain().isBlank()) {
            warnings.add("保留已有行粒度，不覆盖人工设置。");
        }
        if (!file && !keys.current()) {
            throw new BiException(ErrorCode.CONFLICT, "无法核实主表结构和键，请同步元数据并检查驱动权限");
        }
        var compoundKeys =
                keys.foreign().stream()
                        .filter(fk -> fk.keys().size() > 1)
                        .flatMap(fk -> fk.keys().stream())
                        .map(pair -> pair.from().toLowerCase(java.util.Locale.ROOT))
                        .collect(Collectors.toSet());
        var ideas =
                new MetricIdeas(
                        draft,
                        base,
                        primary,
                        model,
                        kind,
                        file ? source : null,
                        compoundKeys,
                        sources);
        var metrics =
                fields.stream()
                        .filter(f ->
                                draft.field(f.key()).orElseThrow().sensitivity()
                                                <= scope.clearance()
                                        || scope.isAdmin())
                        .flatMap(f -> ideas.of(f, warnings).stream())
                        .toList();
        metrics = ModelEvidence.unambiguous(metrics, warnings);
        metrics = MetricAliases.stable(metrics, draft, model, scope, warnings);
        metrics = PriceBasis.paired(metrics, new QuantityProof(source, base, draft), warnings);
        fields = ModelEvidence.explain(fields, metrics, draft, source, base);
        if (file && sources.get(tenant, source.key()).version() != source.version()) {
            throw new BiException(ErrorCode.CONFLICT, "来源批次已变化，请重新分析");
        }
        var signature =
                Hashing.sha256(
                        List.of(
                                        tenant,
                                        scope.permissionFingerprint(),
                                        version,
                                        draft,
                                        model.version(),
                                        source.version(),
                                        Objects.toString(lastSync, ""),
                                        base,
                                        keys,
                                        primary,
                                        metrics,
                                        relations.stream()
                                                .map(r -> r.id() + r.status() + r.evidence())
                                                .toList())
                                .toString());
        return new Analysis(
                new Advice(
                        signature,
                        kind.label(),
                        grain,
                        basis,
                        time,
                        lastSync == null ? null : lastSync.at(),
                        fields,
                        metrics,
                        relations,
                        List.copyOf(warnings)),
                primary,
                complete);
    }

    private String suggestGrain(
            Scope scope,
            List<BusinessField> fields,
            List<String> primary,
            boolean file,
            List<String> warnings) {
        var orderedFields = GrainEvidence.bind(draft, primary);
        String grain =
                primary.isEmpty() && !file
                        ? ModelConcepts.grain(fields, List.of())
                        : orderedFields.isEmpty() ? "" : ModelConcepts.grain(fields, orderedFields);
        if (!primary.isEmpty()
                && (grain.isBlank()
                        || orderedFields.stream()
                                .anyMatch(k ->
                                        draft.field(k).orElseThrow().sensitivity()
                                                > scope.clearance()))) {
            grain = "";
            warnings.add("未能绑定全部可见身份字段，不建议自动采用行粒度。");
        } else if (orderedFields.stream().anyMatch(k -> draft.field(k).orElseThrow().hidden())) {
            warnings.add("采用行粒度不会公开隐藏字段。若要获取对象建议，请先确认并显示完整身份字段再发布。");
        }
        return grain;
    }

    /** 仅采用真实时间列。已有选择还可用时保留，未知、多义或失效时不静默改选。 */
    private @Nullable String suggestTime(
            List<BusinessField> fields, Scope scope, List<String> warnings) {
        var times =
                fields.stream()
                        .filter(f -> !f.protectedField() && f.role() == SemanticType.TIME)
                        .filter(f -> {
                            var original = draft.field(f.key()).orElseThrow();
                            return !original.hidden()
                                    && (scope.isAdmin()
                                            || original.sensitivity() <= scope.clearance())
                                    && original.dataType().equalsIgnoreCase(f.dataType())
                                    && f.dataType()
                                            .toUpperCase(java.util.Locale.ROOT)
                                            .matches("DATE.*|TIMESTAMP.*|SMALLDATETIME");
                        })
                        .toList();
        var selected = draft.timeField();
        if (selected != null && !selected.isBlank()) {
            if (times.stream().anyMatch(f -> f.key().equals(selected))) {
                if (times.size() > 1) {
                    warnings.add("待核实：存在多个日期，保留当前主时间，请核对业务含义。");
                }
                return selected;
            }
            warnings.add("待核实：现有主时间无法从可见列核实，请检查时间角色与字段类型。");
            return null;
        }
        if (times.size() > 1) {
            warnings.add("待核实：存在多个日期，请确认主时间所代表的业务事件。");
        }
        return times.size() == 1 ? times.getFirst().key() : null;
    }

    public DatasetSpec apply(Scope scope, Adoption request) {
        var analysis = analyze(scope, request.version());
        var plan = analysis.plan();
        if (!plan.signature().equals(request.signature())) {
            throw new BiException(ErrorCode.CONFLICT, "结构、模型或关联检查已经变化，请重新分析");
        }
        return adopt(scope, analysis, request.choices());
    }

    /** 构建内存候选时和确认时分别从当前目录生成一次，绝不接受外部提供的分析结果。 */
    DatasetSpec propose(
            Scope scope, java.util.function.BiFunction<Advice, Boolean, List<String>> select) {
        var analysis = analyze(scope, 0);
        var choices = select.apply(analysis.plan(), analysis.complete());
        return choices.isEmpty() ? draft : adopt(scope, analysis, choices);
    }

    private DatasetSpec adopt(Scope scope, Analysis analysis, List<String> choices) {
        var plan = analysis.plan();
        var ids = new HashSet<>(choices);
        if (ids.isEmpty() || ids.size() != choices.size()) {
            throw invalid();
        }
        String grain = draft.grain();
        String time = draft.timeField();
        boolean adoptingGrain = grain.isBlank() && !plan.grain().isBlank() && ids.remove("grain");
        if (adoptingGrain) {
            grain = plan.grain();
        }
        if ((time == null || time.isBlank()) && plan.timeField() != null && ids.remove("time")) {
            time = plan.timeField();
        }
        var next = applyFields(scope, plan, ids);
        List<MetricSpec> metrics = new ArrayList<>(next.metrics());
        for (var m : plan.metrics()) {
            if (ids.remove("metric:" + m.key())) {
                metrics.add(m);
            }
        }
        if (!ids.isEmpty()) {
            throw invalid();
        }
        checkPrices(metrics);
        var adopted =
                new DatasetSpec(
                        next.key(),
                        next.name(),
                        next.description(),
                        next.domain(),
                        next.dataSource(),
                        grain,
                        next.freshnessSla(),
                        next.base(),
                        next.joins(),
                        time,
                        next.fields(),
                        next.dimensions(),
                        metrics,
                        next.segments(),
                        next.baseFilters());
        return adopted.withGrainEvidence(
                adoptingGrain
                        ? GrainEvidence.capture(
                                source, base, adopted, analysis.primary(), plan.kind())
                        : next.grainEvidence());
    }

    private DatasetSpec applyFields(Scope scope, Advice plan, Set<String> ids) {
        var next = draft;
        var tables = tableUses(plan, ids);
        for (var f : plan.fields()) {
            if (f.rename() && ids.remove("field:" + f.key())) {
                next =
                        next.withField(
                                ModelConcepts.rename(next.field(f.key()).orElseThrow(), f.name()));
            }
        }
        for (var r : plan.relations()) {
            if ("READY".equals(r.status()) && ids.remove("join:" + r.id())) {
                next = append(next, r, scope, tables.get(r.table()) > 1);
            }
        }
        return next;
    }

    private void checkPrices(List<MetricSpec> metrics) {
        var proof = new QuantityProof(source, base, draft);
        for (var price : metrics) {
            if (draft.metric(price.key()).isEmpty()
                    && PriceBasis.isRate(price)
                    && metrics.stream().noneMatch(m -> proof.matches(price, m))) {
                throw new BiException(ErrorCode.INVALID_REQUEST, "请同时采用与计价基准相符的数量指标。");
            }
        }
    }

    /** 采用后每张表被关联几次；同一张表关联多次时，字段名要带上角色。 */
    private Map<String, Long> tableUses(Advice plan, Set<String> ids) {
        return java.util.stream.Stream.concat(
                        draft.joins().stream().map(JoinSpec::table),
                        plan.relations().stream()
                                .filter(r ->
                                        "READY".equals(r.status())
                                                && ids.contains("join:" + r.id()))
                                .map(Relation::table))
                .collect(Collectors.groupingBy(t -> t, Collectors.counting()));
    }

    private static BiException invalid() {
        return new BiException(ErrorCode.INVALID_REQUEST, "请选择当前可采用的建议");
    }

    private DatasetSpec append(DatasetSpec spec, Relation r, Scope scope, boolean several) {
        var lookup =
                tables.stream()
                        .filter(t -> t.name().equals(r.table()) && t.schema().equals(base.schema()))
                        .findFirst()
                        .orElseThrow();
        String alias = FieldInference.alias(lookup.name(), new HashSet<>(spec.aliases()));
        var hidden =
                r.keys().stream()
                        .map(KeyPair::lookupColumn)
                        .filter(k ->
                                lookup.columns().stream()
                                        .noneMatch(c ->
                                                c.name().equalsIgnoreCase(k)
                                                        && FieldInference.businessCode(c)))
                        .collect(Collectors.toSet());
        var taken = spec.fields().stream().map(FieldSpec::key).collect(Collectors.toSet());
        var safe =
                new TableMeta(
                        lookup.schema(),
                        lookup.name(),
                        lookup.type(),
                        null,
                        lookup.columns().stream()
                                .filter(c -> !ModelConcepts.sensitive(c))
                                .toList());
        var fields =
                FieldInference.infer(
                        safe,
                        source.type(),
                        alias,
                        hidden,
                        taken,
                        model,
                        spec.dimensions(),
                        draft.key(),
                        naming(lookup, r, several));
        List<FieldSpec> nextFields = new ArrayList<>(spec.fields());
        Set<String> used = new HashSet<>();
        for (var f : fields.fields()) {
            var dimension = f.dimension();
            if (f.role() != SemanticType.DIMENSION || f.hidden() || dimension == null) {
                continue;
            }
            var dim = model.dimension(dimension);
            if (dim.isPresent() && !SemanticSearch.visible(model, dim.get().domain(), scope)) {
                continue;
            }
            if (nextFields.stream().noneMatch(x -> dimension.equals(x.dimension()))) {
                nextFields.add(f);
                used.add(dimension);
            }
        }
        List<DimensionSpec> dims = new ArrayList<>(spec.dimensions());
        fields.dimensions().stream().filter(x -> used.contains(x.key())).forEach(dims::add);
        List<JoinSpec> joins = new ArrayList<>(spec.joins());
        joins.add(
                new JoinSpec(
                        lookup.name(),
                        alias,
                        JoinType.LEFT,
                        RelationFinder.cardinality(keys.primary(), r.keys()),
                        r.keys(),
                        r.evidence()));
        return spec.withModel(joins, nextFields, dims);
    }

    /** 同一张维表承担多个角色时，字段名带上角色，且不与单一角色的维度合并。 */
    private FieldInference.Lookup naming(TableMeta lookup, Relation r, boolean several) {
        String noun = FieldNames.noun(lookup.remarks());
        var key = r.keys().getLast();
        String role = "";
        if (several) {
            role =
                    FieldNames.role(
                            FieldNames.remarks(base, key.baseColumn()),
                            FieldNames.remarks(lookup, key.lookupColumn()),
                            noun);
            if (role.isEmpty()) {
                role = key.baseColumn() + "·";
            }
        }
        return new FieldInference.Lookup(noun, role, source.key(), draft.domain(), true);
    }

    JoinCheck verify(JoinSpec join) {
        if (!finder().matches(join)) {
            return new JoinCheck(false, false, List.of(), 0, 0, "表结构或关联依据已变化，请移除后重新分析");
        }
        return sources.inspectJoin(
                tenant,
                source.key(),
                base.name(),
                join.table(),
                join.keys().stream().map(DatasetSpec.KeyPair::baseColumn).toList(),
                join.keys().stream().map(DatasetSpec.KeyPair::lookupColumn).toList(),
                true);
    }

    /** 先核对目录、实时键及配对关系，确认后才允许发起受权的全量聚合。 */
    RelationAudit audit(JoinSpec join, Scope scope, boolean published) {
        if (!finder().matches(join)) {
            return RelationAudit.unknown(join.alias(), "表结构或关联依据已变化，请移除后重新分析");
        }
        return RelationReview.inspect(
                sources, scope, source, draft, base, keys, model, published, join);
    }
}
