package io.staffos.modeling;

import io.staffos.datasource.DataSourceRecord;
import io.staffos.datasource.DataSourceType;
import io.staffos.datasource.TableMeta;
import io.staffos.language.Vocabulary;
import io.staffos.modeling.DatasetSpec.DimensionSpec;
import io.staffos.modeling.DatasetSpec.FieldSpec;
import io.staffos.modeling.DatasetSpec.JoinSpec;
import io.staffos.modeling.EntityIdentity.Basis;
import io.staffos.modeling.EntityIdentity.Binding;
import io.staffos.modeling.EntityIdentity.Evidence;
import io.staffos.modeling.EntityIdentity.Role;
import io.staffos.semantic.model.Dataset;
import io.staffos.semantic.model.Dimension;
import io.staffos.semantic.model.Enums.DimensionType;
import io.staffos.semantic.model.Enums.JoinType;
import io.staffos.semantic.model.Enums.SemanticType;
import io.staffos.semantic.model.SemanticModel;
import io.staffos.semantic.model.SemanticModel.Owned;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;

/** 只在首次发布时把独立生成的维度对齐到已有定义。绝不按相似度合并，不依赖草稿的保存顺序。 */
final class SharedDimensions {
    private static final Vocabulary TERMS = Vocabulary.of("modeling");
    private final SemanticModel model;
    private final DataSourceRecord source;
    private final Map<String, List<TableMeta>> catalog;

    private SharedDimensions(SemanticModel model, DataSourceRecord source, List<TableMeta> tables) {
        this.model = model;
        this.source = source;
        this.catalog = tables.stream().collect(Collectors.groupingBy(t -> lower(t.name())));
    }

    /** 部署方显式配置的公共维度，仅限同一来源和业务域中确有对应物理字段的绑定。 */
    static boolean catalogReference(
            SemanticModel model,
            FieldInference.Lookup context,
            TableMeta table,
            TableMeta.Column column,
            Dimension dim) {
        String label = ColumnComment.of(column.remarks()).name();
        // 手写 SQL 仅沿用同源同域的预置输出键，不推断查询内部血缘或参与实体合并。
        boolean sqlOutput =
                "SQL".equals(table.type())
                        && !context.dimension()
                        && dim.key().equalsIgnoreCase(column.name());
        if (!dim.domain().equals(context.domain())
                || !sqlOutput && restricted(table)
                || !label.isBlank()
                        && !label.equals(dim.name())
                        && !dim.synonyms().contains(label)) {
            return false;
        }
        return boundInCatalog(model, context, table, column, dim, sqlOutput);
    }

    private static boolean boundInCatalog(
            SemanticModel model,
            FieldInference.Lookup context,
            TableMeta table,
            TableMeta.Column column,
            Dimension dim,
            boolean sqlOutput) {
        for (var ds : model.datasets()) {
            if (!sharedSource(ds, model, context)) {
                continue;
            }
            var f = ds.fieldForDimension(dim.key()).orElse(null);
            if (f == null
                    || f.calculated()
                    || f.sensitivity() != 0
                    || !type(f.dataType()).equals(type(column.dataType()))
                    || !f.expr().equalsIgnoreCase(f.alias() + "." + column.name())) {
                continue;
            }
            if (context.dimension()) {
                if (ds.joins().stream()
                        .anyMatch(j ->
                                j.alias().equals(f.alias()) && j.table().equals(table.name()))) {
                    return true;
                }
            } else if (ds.baseAlias().equals(f.alias())
                    && (sqlOutput
                            || ds.baseTables().contains(table.name())
                            || dim.key().equalsIgnoreCase(column.name())
                                    && dim.name()
                                            .equals(ColumnComment.of(column.remarks()).name()))) {
                return true;
            }
        }
        return false;
    }

    private static boolean sharedSource(
            Dataset ds, SemanticModel model, FieldInference.Lookup context) {
        return ds.dataSource().equals(context.source())
                && ds.domain().equals(context.domain())
                && !ds.customSql()
                && ds.family() == null
                && model.owner(Owned.DATASET, ds.key()).isEmpty();
    }

    static DatasetSpec align(
            DatasetStore store,
            DatasetRecord record,
            DatasetSpec draft,
            SemanticModel model,
            DataSourceRecord source,
            List<TableMeta> tables,
            List<Issue> issues) {
        var previous = record.published();
        if (previous != null) {
            protectOwner(previous, draft, model, issues);
            return draft;
        }
        if (!eligible(draft, source)
                || !automatic(store, draft)
                || draft.dimensions().isEmpty()
                || PlanRowPolicies.required(model, draft)) {
            return draft;
        }
        var shared = new SharedDimensions(model, source, tables);
        var existing =
                store.list(record.tenant()).stream()
                        .filter(r ->
                                record.tenant().equals(r.tenant())
                                        && r.status() != DatasetRecord.Status.FAILED)
                        .map(DatasetRecord::published)
                        .filter(Objects::nonNull)
                        .filter(ds ->
                                !ds.key().equals(draft.key())
                                        && ds.domain().equals(draft.domain())
                                        && eligible(ds, source)
                                        && !PlanRowPolicies.required(model, ds))
                        .filter(ds ->
                                model.owner(Owned.DATASET, ds.key())
                                        .filter(record.tenant()::equals)
                                        .isPresent())
                        .toList();
        return shared.align(draft, existing, issues);
    }

    private static boolean automatic(DatasetStore store, DatasetSpec draft) {
        return store.fromPlan(draft.key())
                || draft.grainEvidence() != null
                || draft.joins().stream().anyMatch(j -> j.evidence() != null);
    }

    private static boolean eligible(DatasetSpec spec, DataSourceRecord source) {
        var sync = source.lastSync();
        return source.type() != DataSourceType.FILE
                && sync != null
                && !sync.truncated()
                && spec.dataSource().equals(source.key())
                && spec.segments().isEmpty()
                && !spec.base().customSql();
    }

    private static void protectOwner(
            DatasetSpec previous, DatasetSpec draft, SemanticModel model, List<Issue> issues) {
        for (var dim : previous.dimensions()) {
            if (model.datasets().stream()
                    .noneMatch(ds ->
                            !ds.key().equals(previous.key())
                                    && ds.fieldForDimension(dim.key()).isPresent())) {
                continue;
            }
            if (draft.dimension(dim.key()).filter(dim::equals).isEmpty()
                    || !unchanged(previous, draft, dim.key())) {
                issues.add(Issue.error("dimension:" + dim.key(), "共享维度已有其他数据集引用，请先解除引用或新建独立维度。"));
            }
        }
    }

    /** 引用仍在使用时，不能仅保留字段名而换掉底表、角色或复合关联键。 */
    private static boolean unchanged(DatasetSpec previous, DatasetSpec draft, String key) {
        var old = fields(previous, key);
        if (!old.equals(fields(draft, key))
                || !previous.base().sameSource(draft.base())
                || !previous.segments().equals(draft.segments())) {
            return false;
        }
        for (var f : old) {
            if (!f.alias().equals(previous.base().alias())
                    && !binding(previous, f.alias()).equals(binding(draft, f.alias()))) {
                return false;
            }
        }
        return true;
    }

    private static List<JoinSpec> binding(DatasetSpec spec, String alias) {
        return spec.joins().stream()
                .filter(j -> j.alias().equals(alias))
                .map(j -> new JoinSpec(j.table(), j.alias(), j.type(), j.cardinality(), j.keys()))
                .toList();
    }

    private static List<FieldSpec> fields(DatasetSpec spec, String key) {
        return spec.fields().stream().filter(f -> key.equals(f.dimension())).toList();
    }

    private DatasetSpec align(DatasetSpec draft, List<DatasetSpec> existing, List<Issue> issues) {
        if (existing.isEmpty() || !verified(draft)) {
            return draft;
        }
        var owners = new HashMap<EntityIdentity, Set<String>>();
        for (var ds : existing) {
            if (!verified(ds)) {
                continue;
            }
            for (var dim : ds.dimensions()) {
                var proof = identity(ds, dim);
                if (proof != null && actual(ds, dim)) {
                    owners.computeIfAbsent(proof, k -> new HashSet<>()).add(dim.key());
                }
            }
        }
        var refs = new LinkedHashMap<String, String>();
        var proposed = new HashMap<String, EntityIdentity>();
        var requests = new HashMap<EntityIdentity, Integer>();
        for (var d : draft.dimensions()) {
            var evidence = identity(draft, d);
            if (evidence != null) {
                proposed.put(d.key(), evidence);
                requests.merge(evidence, 1, Integer::sum);
            }
        }
        var occupied =
                draft.fields().stream()
                        .map(FieldSpec::dimension)
                        .filter(Objects::nonNull)
                        .collect(Collectors.toSet());
        for (var d : draft.dimensions()) {
            var proof = proposed.get(d.key());
            if (proof == null || !owners.containsKey(proof)) {
                continue;
            }
            var matches = owners.get(proof);
            if (requests.get(proof) != 1
                    || matches.size() != 1
                    || occupied.contains(matches.iterator().next())) {
                issues.add(Issue.warning("dimension:" + d.key(), "共同实体有多个可能绑定，保留当前独立维度。"));
                continue;
            }
            var key = matches.iterator().next();
            refs.put(d.key(), key);
            if (!model.dimension(key).orElseThrow().synonyms().equals(d.synonyms())) {
                issues.add(Issue.warning("dimension:" + d.key(), "沿用正式维度的现有词义，当前草稿别名不自动改写共享定义。"));
            }
            issues.add(
                    Issue.warning(
                            "dimension:" + d.key(),
                            "发布后「"
                                    + d.name()
                                    + "」将引用已发布维度 "
                                    + key
                                    + "。依据为"
                                    + proof.reason()
                                    + "，不会合并事实明细。"));
        }
        if (refs.isEmpty()) {
            return draft;
        }
        var fields = draft.fields().stream().map(f -> map(f, refs)).toList();
        var dims = draft.dimensions().stream().filter(d -> !refs.containsKey(d.key())).toList();
        return draft.withModel(draft.joins(), fields, dims);
    }

    /** 每份表只复核一次完整行身份，避免对每列重复生成全表摘要。 */
    private boolean verified(DatasetSpec spec) {
        var base = table(spec.base().table());
        var proof = spec.grainEvidence();
        return base != null && proof != null && proof.coversIdentity(source, base, spec);
    }

    private boolean actual(DatasetSpec owner, DimensionSpec def) {
        var ds = model.dataset(owner.key()).orElse(null);
        var dim = model.dimension(def.key()).orElse(null);
        if (ds == null
                || dim == null
                || !dim.domain().equals(owner.domain())
                || !dim.name().equals(def.name())
                || !dim.type().equals(def.type())
                || !dim.synonyms().equals(def.synonyms())
                || !dim.values()
                        .equals(
                                def.values().stream()
                                        .map(v ->
                                                new Dimension.DimensionValue(
                                                        v.value(), v.aliases(), v.label()))
                                        .toList())
                || model.rowPolicies().stream().anyMatch(p -> p.dimension().equals(def.key()))) {
            return false;
        }
        var original = fields(owner, def.key()).getFirst();
        return ds.fieldForDimension(def.key())
                .filter(f ->
                        !f.calculated()
                                && f.sensitivity() == 0
                                && f.expr().equals(original.alias() + "." + original.column()))
                .isPresent();
    }

    private static FieldSpec map(FieldSpec field, Map<String, String> refs) {
        var key = refs.get(field.dimension());
        if (key == null) {
            return field;
        }
        return new FieldSpec(
                field.key(),
                field.alias(),
                field.column(),
                field.dataType(),
                field.role(),
                field.name(),
                field.description(),
                field.sensitivity(),
                field.hidden(),
                key,
                field.suspectedSensitive(),
                field.calc());
    }

    private @Nullable EntityIdentity identity(DatasetSpec spec, DimensionSpec dim) {
        var fields = fields(spec, dim.key());
        if (fields.size() != 1 || dim.type() != DimensionType.NORMAL || dim.parent() != null) {
            return null;
        }
        var field = fields.getFirst();
        if (field.hidden()
                || field.calculated()
                || field.sensitivity() != 0
                || field.suspectedSensitive()
                || field.role() != SemanticType.DIMENSION
                || !field.name().equals(dim.name())) {
            return null;
        }
        return identity(spec, dim, field);
    }

    private @Nullable EntityIdentity identity(
            DatasetSpec spec, DimensionSpec dim, FieldSpec field) {
        var base = table(spec.base().table());
        var target = table(spec.tableOf(field.alias()).orElse(""));
        if (base == null || target == null || !base.schema().equals(target.schema())) {
            return null;
        }
        var column = column(target, field.column());
        if (column == null
                || restrictedField(target, field.column())
                || !type(column.dataType()).equals(type(field.dataType()))) {
            return null;
        }
        var note = ColumnComment.of(BusinessGloss.read(column.remarks()).primary());
        if (!ValueAliases.coded(dim.name(), note.codes()).equals(dim.values())) {
            return null;
        }
        var path = sourceKey(spec, field, base, target, column, note);
        if (path == null) {
            return null;
        }
        String attribute = lower(field.column());
        if (path.basis() == Basis.CODEBOOK && !EntityIdentity.directional(field.column())) {
            attribute = EntityIdentity.stem(field.column());
        }
        return new EntityIdentity(
                base.schema(), path, attribute, type(field.dataType()), dim.name(), dim.values());
    }

    private @Nullable Evidence sourceKey(
            DatasetSpec spec,
            FieldSpec f,
            TableMeta base,
            TableMeta target,
            TableMeta.Column column,
            ColumnComment note) {
        if (!f.alias().equals(spec.base().alias())) {
            return lookup(spec, f.alias(), base, target);
        }
        String label = note.name();
        if (label.length() < 2 || !label.equals(f.name()) || TERMS.is("entity.generic", label)) {
            return null;
        }
        if (note.codes().size() >= 2 && !column.primaryKey()) {
            return localIdentity(spec, base, column, Basis.CODEBOOK, List.of());
        }
        if (label.matches(".*" + TERMS.rx("entity.identifier") + "$")
                && label.length() >= 4
                && !TERMS.is("role.identifier", f.column())) {
            return localIdentity(spec, base, column, Basis.IDENTIFIER, List.of());
        }
        return companion(spec, base, column, label);
    }

    private @Nullable Evidence companion(
            DatasetSpec spec, TableMeta table, TableMeta.Column column, String label) {
        String key = lower(column.name());
        String stem = key.replaceFirst("_" + RelationFinder.RELATIONS.rx("field.title") + "$", "");
        String noun = label.replaceFirst(TERMS.rx("entity.name") + "$", "");
        if (noun.length() < 2
                || !stem.matches("[a-z][a-z0-9_]{1,50}")
                || TERMS.is("role.generic", stem)) {
            return null;
        }
        var keys =
                table.columns().stream()
                        .filter(c ->
                                lower(c.name()).matches(stem + "_" + TERMS.rx("key.reference")))
                        .toList();
        if (keys.size() != 1) {
            return null;
        }
        var id = keys.getFirst();
        var desc = ColumnComment.of(id.remarks()).name();
        if (ModelConcepts.sensitive(id)
                || !publicKey(spec, table, id.name())
                || !desc.matches(".*" + TERMS.rx("entity.identifier") + "$")
                || !FieldNames.entity(desc).equals(noun)) {
            return null;
        }
        var identity = new Binding(new Role(lower(id.name()), desc), "", type(id.dataType()));
        return localIdentity(spec, table, id, Basis.COMPANION, List.of(identity));
    }

    /** 本表名称和编号不能覆盖已采用的关联。存在关联时，目标表与整组角色映射也必须一致。 */
    private @Nullable Evidence localIdentity(
            DatasetSpec spec,
            TableMeta base,
            TableMeta.Column key,
            Basis basis,
            List<Binding> local) {
        var joins =
                spec.joins().stream()
                        .filter(j ->
                                j.keys().stream()
                                        .anyMatch(k -> k.baseColumn().equalsIgnoreCase(key.name())))
                        .toList();
        if (joins.isEmpty()) {
            return new Evidence(basis, "", local);
        }
        if (joins.size() != 1) {
            return null;
        }
        var join = joins.getFirst();
        var target = table(join.table());
        if (target == null || !base.schema().equals(target.schema())) {
            return null;
        }
        var path = lookup(spec, join.alias(), base, target);
        if (path == null) {
            return null;
        }
        var bindings = new ArrayList<>(local);
        bindings.addAll(path.keys());
        return new Evidence(basis, path.target(), bindings);
    }

    /** 隐藏的技术编号允许作为结构依据；改为受限字段后，编号不再参与任何自动对齐。 */
    private boolean publicKey(DatasetSpec spec, TableMeta base, String column) {
        var keys =
                spec.fields().stream()
                        .filter(f ->
                                f.alias().equals(spec.base().alias())
                                        && !f.calculated()
                                        && f.column().equalsIgnoreCase(column))
                        .toList();
        return keys.size() == 1
                && keys.getFirst().sensitivity() == 0
                && keys.getFirst().role() != SemanticType.MEASURE
                && (!keys.getFirst().hidden() || keys.getFirst().role() == SemanticType.IDENTIFIER)
                && !keys.getFirst().suspectedSensitive()
                && !restrictedField(base, column);
    }

    private @Nullable Evidence lookup(
            DatasetSpec spec, String alias, TableMeta base, TableMeta target) {
        var joins = spec.joins().stream().filter(j -> j.table().equals(target.name())).toList();
        if (joins.size() != 1) {
            return null;
        }
        JoinSpec join = joins.getFirst();
        if (join.type() != JoinType.LEFT
                || !join.alias().equals(alias)
                || !RelationStamp.current(join.evidence(), source, base, target, join.keys())
                || !RelationStamp.complete(
                        target,
                        join.keys().stream().map(DatasetSpec.KeyPair::lookupColumn).toList())) {
            return null;
        }
        var roles = new HashSet<Role>();
        var bindings = new ArrayList<Binding>();
        for (var pair : join.keys()) {
            var left = column(base, pair.baseColumn());
            var right = column(target, pair.lookupColumn());
            if (left == null
                    || right == null
                    || !publicKey(spec, base, left.name())
                    || restrictedField(target, right.name())
                    || !type(left.dataType()).equals(type(right.dataType()))) {
                return null;
            }
            // 无唯一声明时不得放宽键名。已验证的同源结构路径只允许完全一致的来源键与角色。
            var role =
                    Objects.requireNonNull(join.evidence()).startsWith(RelationStamp.DECLARED)
                            ? EntityIdentity.role(left)
                            : new Role(lower(left.name()), ColumnComment.of(left.remarks()).name());
            if (!roles.add(role)) {
                return null;
            }
            bindings.add(new Binding(role, lower(right.name()), type(right.dataType())));
        }
        // 配对本身来自已复验的外键顺序。仅在对照两份事实时按目标列规范化，不能拆开排序。
        bindings.sort(Comparator.comparing(Binding::destination));
        return new Evidence(Basis.FOREIGN, target.qualifiedName(), bindings);
    }

    private boolean restrictedField(TableMeta table, String column) {
        return model.table(source.key(), table.name()).stream()
                .flatMap(t -> t.columns().stream())
                .anyMatch(c -> c.name().equalsIgnoreCase(column) && c.sensitivity() != 0);
    }

    private @Nullable TableMeta table(String name) {
        var matches = catalog.getOrDefault(lower(name), List.of());
        if (matches.size() != 1 || restricted(matches.getFirst())) {
            return null;
        }
        var t = matches.getFirst();
        return model.table(source.key(), t.name())
                        .filter(v -> !v.rowPolicies().isEmpty())
                        .isPresent()
                ? null
                : t;
    }

    private static boolean restricted(TableMeta table) {
        return !table.type().equals("TABLE")
                || RelationFinder.temporal(table)
                || ModelConcepts.bridge(table) && !ModelConcepts.referenceShape(table)
                || PlanTable.versioned(table.name());
    }

    private static TableMeta.@Nullable Column column(TableMeta t, String key) {
        var cols = t.columns().stream().filter(c -> c.name().equalsIgnoreCase(key)).toList();
        return cols.size() == 1 && !ModelConcepts.sensitive(cols.getFirst())
                ? cols.getFirst()
                : null;
    }

    private static String lower(String text) {
        return text.toLowerCase(Locale.ROOT);
    }

    private static String type(String text) {
        return lower(text).replaceFirst("^character varying", "varchar");
    }

    /** 同时发布或后续重发所有者时，不能依赖写入时间重放。先装载提供维度的定义。 */
    static List<DatasetRecord> inDependencyOrder(List<DatasetRecord> records) {
        var pending =
                new ArrayList<>(
                        records.stream()
                                .filter(r -> r.published() != null)
                                .sorted(Comparator.comparing(r -> String.valueOf(r.publishedAt())))
                                .toList());
        var dependencies = new HashMap<String, Set<String>>();
        var provides = new HashMap<String, String>();
        for (var r : pending) {
            var spec = Objects.requireNonNull(r.published());
            spec.dimensions().forEach(d -> provides.put(d.key(), spec.key()));
            dependencies.put(
                    spec.key(),
                    spec.fields().stream()
                            .map(FieldSpec::dimension)
                            .filter(Objects::nonNull)
                            .collect(Collectors.toSet()));
        }
        var loaded = new HashSet<String>();
        List<DatasetRecord> out = new ArrayList<>();
        while (!pending.isEmpty()) {
            var first =
                    pending.stream()
                            .filter(r ->
                                    dependencies.get(r.key()).stream()
                                            .map(provides::get)
                                            .allMatch(k ->
                                                    k == null
                                                            || k.equals(r.key())
                                                            || loaded.contains(k)))
                            .findFirst()
                            .orElse(pending.getFirst());
            pending.remove(first);
            loaded.add(first.key());
            out.add(first);
        }
        return out;
    }
}
