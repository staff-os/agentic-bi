package io.staffos.query.compile;

import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.common.Scope;
import io.staffos.query.acl.PermissionEngine;
import io.staffos.query.result.QualityLookup;
import io.staffos.semantic.model.Dataset;
import io.staffos.semantic.model.Dataset.DatasetField;
import io.staffos.semantic.model.Dataset.Join;
import io.staffos.semantic.model.Enums.Cardinality;
import io.staffos.semantic.model.Enums.JoinType;
import io.staffos.semantic.model.OntologyAsset;
import io.staffos.semantic.model.OntologyAsset.Mode;
import io.staffos.semantic.model.OntologyAsset.TimeBinding;
import io.staffos.semantic.model.SemanticModel;
import io.staffos.semantic.service.OntologyValidator;
import java.time.DateTimeException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;

/** 将单条已核验关系绑定为查询专用视图。业务键只能来自当前语义模型，不接收物理表达式。 */
public record RelationBinding(
        Dataset fact,
        Dataset target,
        OntologyAsset sourceObject,
        OntologyAsset targetObject,
        OntologyAsset relation,
        Join join,
        Dialect dialect) {
    private static final String ALIAS = "bi_related";

    public static RelationBinding resolve(
            SemanticModel model,
            Scope scope,
            PermissionEngine permissions,
            OntologyAsset definition,
            @Nullable String observed) {
        OntologyValidator.validate(definition, model);
        var r = Objects.requireNonNull(definition.relation());
        if (r.cardinality() == Cardinality.ONE_TO_MANY) {
            throw refused("FAN_OUT", "一对多关系不能参与汇总，请从明细侧单独查询");
        }
        var from = model.ontologyAsset(r.source().id()).orElseThrow();
        var to = model.ontologyAsset(r.target().id()).orElseThrow();
        var fact = model.dataset(from.dataset()).orElseThrow();
        var target = model.dataset(to.dataset()).orElseThrow();
        permissions.requireDomain(model, fact.domain(), scope, "业务对象");
        permissions.requireDomain(model, target.domain(), scope, "关联对象");
        if (!permissions.rowFilters(model, target, scope).isEmpty()) {
            throw refused("SCOPE_UNPROVEN", "无法证明目标行权限与关联范围一致");
        }
        if (fact.customSql()
                || target.customSql()
                || target.family() != null
                || !target.joins().isEmpty()
                || !target.baseFilters().isEmpty()
                || fact.baseAlias().equals(ALIAS)
                || fact.joins().stream().anyMatch(j -> j.alias().equals(ALIAS))) {
            throw refused("UNSUPPORTED_BINDING", "目标须为无默认过滤的单一主表，且两端都使用已核验的物理绑定");
        }
        table(target);
        checkHistory(from, to, fact, target, r, permissions, scope);
        var window = window(fact, target, r.timeBinding(), observed, permissions, scope);
        String on =
                r.keyPairs().stream()
                        .map(pair -> {
                            var left = field(fact, pair.from(), permissions, scope);
                            var right = field(target, pair.to(), permissions, scope);
                            return fact.baseAlias() + "." + left + " = " + ALIAS + "." + right;
                        })
                        .collect(Collectors.joining(" AND "));
        var binding =
                new Dataset.BoundRelation(
                        definition.id(),
                        definition.revision(),
                        QualityLookup.binding(fact),
                        target.key(),
                        QualityLookup.binding(target),
                        window);
        var join =
                new Join(
                        target.baseTables().getFirst(),
                        ALIAS,
                        on,
                        r.cardinality(),
                        JoinType.INNER,
                        binding);
        return new RelationBinding(
                fact,
                target,
                from,
                to,
                definition,
                join,
                Dialect.of(model.dataSource(fact.dataSource()).orElseThrow().dialect()));
    }

    /** 历史复合身份若由自然键和生效起点组成，去掉起点后余下的键必须整组参与关联。 */
    private static void checkHistory(
            OntologyAsset source,
            OntologyAsset destination,
            Dataset fact,
            Dataset target,
            OntologyAsset.OntologyRelation relation,
            PermissionEngine permissions,
            Scope scope) {
        var time = relation.timeBinding();
        if (time.mode() != Mode.AT_EVENT && time.mode() != Mode.AS_OF) {
            return;
        }
        String role = source.occurredAt() == null ? fact.timeField() : source.occurredAt();
        if (time.mode() == Mode.AT_EVENT && !Objects.equals(role, time.factTime())) {
            throw refused("TIME_ROLE_REQUIRED", "关系的事实时间与业务发生时间不一致");
        }
        var natural =
                relation.keyPairs().stream()
                        .map(OntologyAsset.OntologyKeyPair::to)
                        .collect(Collectors.toSet());
        if (destination.identityFields().contains(time.validFrom())) {
            var expected = new java.util.HashSet<>(destination.identityFields());
            expected.remove(time.validFrom());
            if (!expected.equals(natural)) {
                throw refused("INCOMPLETE_KEY", "历史维度必须按完整自然键和生效时间定位");
            }
        }
        // 语义字段名不同也可能映射到同一个原始列，不能重复使用一列伪装复合键。
        var left = new java.util.HashSet<String>();
        var right = new java.util.HashSet<String>();
        right.add(field(target, Objects.requireNonNull(time.validFrom()), permissions, scope));
        if (!right.add(field(target, Objects.requireNonNull(time.validTo()), permissions, scope))) {
            throw refused("INVALID_INTERVAL", "生效和失效字段不能指向同一列");
        }
        for (var key : relation.keyPairs()) {
            if (!left.add(field(fact, key.from(), permissions, scope))
                    || !right.add(field(target, key.to(), permissions, scope))) {
                throw refused("INCOMPLETE_KEY", "历史归属的自然键和有效期列不能重复");
            }
        }
    }

    /** 跨版本的维度不能直接替代事实表已有的同名维度。 */
    public SemanticModel apply(
            SemanticModel model, String dimension, Scope scope, PermissionEngine permissions) {
        if (!model.dataset(fact.key()).filter(fact::equals).isPresent()
                || !model.dataset(target.key()).filter(target::equals).isPresent()
                || target.fields().stream().filter(v -> dimension.equals(v.dimension())).count()
                        != 1) {
            throw refused("AMBIGUOUS_OBJECT", "关系绑定已变化或目标维度不唯一，请重新选择");
        }
        var f =
                target.fieldForDimension(dimension)
                        .orElseThrow(() -> refused("UNKNOWN_PROPERTY", "未找到关联维度"));
        if (targetObject.properties().stream().noneMatch(p -> p.field().equals(f.key()))) {
            throw refused("UNKNOWN_PROPERTY", "请先绑定目标属性");
        }
        var key = "bound_" + io.staffos.common.Hashing.shortSha256(relation.id() + "|" + dimension);
        if (fact.fieldForDimension(dimension).isPresent() || fact.field(key).isPresent()) {
            throw refused("AMBIGUOUS_OBJECT", "源表已有这一维度，请使用不同的历史归属维度标识");
        }
        String column = field(target, f.key(), permissions, scope);
        var exposed =
                new DatasetField(
                        key,
                        ALIAS + "." + column,
                        f.dataType(),
                        f.semanticType(),
                        f.sensitivity(),
                        dimension,
                        f.description());
        var fields = new ArrayList<>(fact.fields());
        fields.add(exposed);
        var joins = new ArrayList<>(fact.joins());
        joins.add(join);
        var ds =
                new Dataset(
                        fact.key(),
                        fact.name(),
                        fact.domain(),
                        fact.type(),
                        fact.grain(),
                        fact.dataSource(),
                        fact.baseTable(),
                        fact.baseAlias(),
                        joins,
                        fact.timeField(),
                        fact.freshnessSla(),
                        fields,
                        fact.baseSql(),
                        fact.family(),
                        fact.baseFilters());
        return model.toBuilder().version(model.version()).putDataset(ds).build();
    }

    private static Dataset.@Nullable Window window(
            Dataset fact,
            Dataset target,
            TimeBinding time,
            @Nullable String observed,
            PermissionEngine permissions,
            Scope scope) {
        if (time.mode() != Mode.AS_OF && observed != null) {
            throw refused("TIME_ROLE_REQUIRED", "只有按观察时点归属才能指定观察时间");
        }
        if (time.mode() != Mode.AS_OF && time.mode() != Mode.AT_EVENT) {
            return null;
        }
        boolean day = "DATE".equals(time.precision());
        var from = field(target, Objects.requireNonNull(time.validFrom()), permissions, scope);
        var to = field(target, Objects.requireNonNull(time.validTo()), permissions, scope);
        if (time.mode() == Mode.AT_EVENT) {
            return new Dataset.Window(
                    field(fact, Objects.requireNonNull(time.factTime()), permissions, scope),
                    from,
                    to,
                    null,
                    day);
        }
        if (observed == null || observed.isBlank()) {
            throw refused("TIME_ROLE_REQUIRED", "请指定观察时点");
        }
        try {
            var value =
                    day ? LocalDate.parse(observed).atStartOfDay() : LocalDateTime.parse(observed);
            if (!day && ZoneId.of(time.zone()).getRules().getValidOffsets(value).size() != 1) {
                throw refused("AMBIGUOUS_TIME", "观察时点在业务时区有歧义");
            }
            return new Dataset.Window(null, from, to, value, day);
        } catch (DateTimeException invalid) {
            throw refused("TIME_ROLE_REQUIRED", "请按声明的日期或时间戳精度填写观察时点");
        }
    }

    static String field(Dataset ds, String key, PermissionEngine permissions, Scope scope) {
        var f = ds.field(key).orElseThrow(() -> refused("UNKNOWN_FIELD", "关联字段不可用"));
        permissions.requireField(ds, f, scope);
        if (f.calculated()
                || !ds.baseAlias().equals(f.alias())
                || !f.expr().startsWith(ds.baseAlias() + ".")) {
            throw refused("UNSUPPORTED_BINDING", "关联字段须直接绑定主表列");
        }
        String column = f.expr().substring(ds.baseAlias().length() + 1);
        if (!column.matches("[a-zA-Z_][a-zA-Z0-9_]*")) {
            throw refused("UNSUPPORTED_BINDING", "关联字段不是单一的物理列");
        }
        return column;
    }

    static String table(Dataset ds) {
        List<String> tables = ds.baseTables();
        if (tables.size() != 1
                || !tables.getFirst()
                        .matches("[a-zA-Z_][a-zA-Z0-9_]*(\\.[a-zA-Z_][a-zA-Z0-9_]*){0,2}")) {
            throw refused("UNSUPPORTED_BINDING", "全量检查仅支持已登记的简单单表");
        }
        return tables.getFirst();
    }

    static BiException refused(String code, String message) {
        return new BiException(ErrorCode.INVALID_QUERY, message, Map.of("reason", code));
    }
}
