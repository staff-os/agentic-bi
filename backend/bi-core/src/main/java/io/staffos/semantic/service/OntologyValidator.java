package io.staffos.semantic.service;

import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.semantic.model.Dataset;
import io.staffos.semantic.model.Dataset.DatasetField;
import io.staffos.semantic.model.Enums.CaliberStatus;
import io.staffos.semantic.model.Enums.Cardinality;
import io.staffos.semantic.model.Enums.SemanticType;
import io.staffos.semantic.model.OntologyAsset;
import io.staffos.semantic.model.OntologyAsset.Kind;
import io.staffos.semantic.model.OntologyAsset.Mode;
import io.staffos.semantic.model.OntologyAsset.OntologyKeyPair;
import io.staffos.semantic.model.OntologyAsset.OntologyRelation;
import io.staffos.semantic.model.OntologyAsset.Ref;
import io.staffos.semantic.model.OntologyAsset.TimeBinding;
import io.staffos.semantic.model.SemanticModel;
import io.staffos.semantic.model.SemanticModel.Owned;
import java.time.DateTimeException;
import java.time.ZoneId;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/** 仅校验目录结构、语义类型、引用和粒度声明。源数据的唯一性及历史覆盖要另行验证。 */
public final class OntologyValidator {
    private static final Pattern KEY = Pattern.compile("[a-z][a-z0-9_]{0,62}");

    private OntologyValidator() {}

    /** 按每个资产自己的租户视图验证，避免改动共享数据集时破坏其他租户的已发布定义。 */
    static void validateSnapshot(SemanticModel model) {
        record Name(String tenant, Kind kind, String key) {}
        Set<Name> seen = new HashSet<>();
        for (OntologyAsset asset : model.ontologyAssets()) {
            String tenant = model.owner(Owned.ONTOLOGY, asset.id()).orElse(SemanticModel.NOBODY);
            if (tenant.equals(SemanticModel.NOBODY)) {
                continue;
            }
            try {
                validateDefinition(asset, model.forTenant(tenant));
                require(seen.add(new Name(tenant, asset.kind(), asset.key())), "key", "业务定义键重复");
            } catch (BiException ex) {
                // 此处可能检查到其他租户的资产，不能向发起变更的人返回它的名称或标识。
                throw new SemanticModelException(List.of("变更与已发布的业务定义冲突，请先核对依赖关系"));
            }
        }
    }

    /** 提交或审批时只传入当前租户视图。 */
    public static void validate(OntologyAsset asset, SemanticModel tenantModel) {
        validateDefinition(asset, tenantModel);
        // 下线必须立即生效，历史定义保留引用，但不能再提交或发布。
        for (String key : asset.metricRefs()) {
            var metric = tenantModel.metric(key).orElseThrow();
            require(!Boolean.TRUE.equals(metric.offline()), "metricRefs", "指标已下线");
        }
        for (OntologyAsset other : tenantModel.ontologyAssets()) {
            require(
                    asset.id().equals(other.id())
                            || asset.kind() != other.kind()
                            || !asset.key().equals(other.key()),
                    "key",
                    "同类业务定义键已存在");
        }
    }

    private static void validateDefinition(OntologyAsset asset, SemanticModel model) {
        text(asset.id(), "id", 128);
        require(asset.revision() > 0, "revision", "缺少有效的业务定义版本");
        require(asset.kind() != null, "kind", "请选择业务定义类型");
        key(asset.key(), "key");
        text(asset.label(), "label", 128);
        text(asset.stewardRef(), "stewardRef", 128);
        key(asset.domain(), "domain");
        require(model.domain(asset.domain()).isPresent(), "domain", "业务域不可用");
        if (asset.kind() == Kind.RELATION) {
            require(asset.profile() == null, "profile", "关系使用端点的业务约定");
            checkRelation(asset, model);
            return;
        }
        require(asset.relation() == null, "relation", "对象和事件不能内嵌关系");
        Dataset ds = dataset(asset, model);
        text(asset.grain(), "grain", 256);
        unique(asset.identityFields(), "identityFields", 16);
        require(!asset.identityFields().isEmpty(), "identityFields", "请设置身份字段");
        for (String id : asset.identityFields()) {
            keyField(ds, id, "identityFields");
        }
        checkProperties(asset, ds);
        checkProfile(asset);
        unique(asset.metricRefs(), "metricRefs", 64);
        for (String metric : asset.metricRefs()) {
            checkMetric(model, ds, metric);
        }
        if (asset.kind() == Kind.EVENT) {
            checkEvent(asset, model, ds);
        } else {
            require(
                    asset.occurredAt() == null && asset.subjects().isEmpty(),
                    "subjects",
                    "业务对象不能设置事件时间或事件主体");
        }
    }

    private static void checkProfile(OntologyAsset asset) {
        var profile = asset.profile();
        if (profile == null) {
            return;
        }
        key(profile.namespace(), "profile.namespace");
        text(profile.timeRole(), "profile.timeRole", 48);
        require(
                "natural".equals(profile.calendar()) || "fiscal".equals(profile.calendar()),
                "profile.calendar",
                "日历无效");
        text(profile.zone(), "profile.zone", 64);
        try {
            ZoneId.of(profile.zone());
        } catch (DateTimeException e) {
            throw invalid("profile.zone", "时区无效");
        }
        require(
                profile.currency() == null || profile.currency().matches("[A-Z]{3}"),
                "profile.currency",
                "请使用三位币种代码");
        var codes = profile.allowedCodes();
        if (profile.stateProperty() == null) {
            require(
                    codes.isEmpty()
                            && profile.terminalCodes().isEmpty()
                            && profile.transitions().isEmpty(),
                    "profile",
                    "未设置状态字段，不能配置状态迁移");
            return;
        }
        require(
                asset.properties().stream()
                        .anyMatch(p ->
                                p.id().equals(profile.stateProperty())
                                        && p.semanticType() == SemanticType.DIMENSION),
                "profile.stateProperty",
                "请选择已绑定的状态维度属性");
        require(
                !codes.isEmpty()
                        && codes.size() <= 64
                        && new HashSet<>(codes).size() == codes.size(),
                "profile",
                "状态枚举缺失或重复");
        for (var code : codes) {
            require(code.matches("[\\p{L}\\p{N}_-]{1,40}"), "profile", "状态代码无效");
        }
        require(
                codes.containsAll(profile.terminalCodes()) && profile.transitions().size() <= 128,
                "profile",
                "未知终态或过多迁移");
        for (String transition : profile.transitions()) {
            String[] edge = transition.split(">", -1);
            require(
                    edge.length == 2
                            && codes.contains(edge[0])
                            && codes.contains(edge[1])
                            && !profile.terminalCodes().contains(edge[0])
                            && !edge[0].equals(edge[1]),
                    "profile",
                    "迁移必须连接已声明的不同状态，终态不能继续迁移");
        }
    }

    private static void checkEvent(OntologyAsset asset, SemanticModel model, Dataset ds) {
        timeField(ds, asset.occurredAt(), "occurredAt");
        require(
                !asset.subjects().isEmpty() && asset.subjects().size() <= 16,
                "subjects",
                "请选择 1 至 16 个事件主体");
        Set<String> ids = new HashSet<>();
        for (Ref ref : asset.subjects()) {
            require(ref.kind() == Kind.OBJECT && ids.add(ref.id()), "subjects", "事件主体须为不重复的业务对象");
            resolve(model, ref, asset.domain(), "subjects");
        }
    }

    private static Dataset dataset(OntologyAsset asset, SemanticModel model) {
        String key = asset.dataset();
        key(key, "dataset");
        return model.dataset(java.util.Objects.requireNonNull(key))
                .filter(d -> d.domain().equals(asset.domain()))
                .orElseThrow(() -> invalid("dataset", "请选择当前业务域可用的数据集"));
    }

    private static void checkProperties(OntologyAsset asset, Dataset ds) {
        require(asset.properties().size() <= 128, "properties", "属性数量超过上限");
        Set<String> ids = new HashSet<>();
        for (var p : asset.properties()) {
            key(p.id(), "properties.id");
            require(ids.add(p.id()), "properties.id", "属性标识重复");
            DatasetField f = field(ds, p.field(), "properties.field");
            require(
                    p.semanticType() != null && f.semanticType() == p.semanticType(),
                    "properties.semanticType",
                    "属性类型与字段类型不符");
            text(p.role(), "properties.role", 64);
            if (f.semanticType() == SemanticType.MEASURE || p.unit() != null) {
                text(p.unit(), "properties.unit", 32);
            }
        }
    }

    private static void checkMetric(SemanticModel model, Dataset ds, String key) {
        key(key, "metricRefs");
        boolean valid =
                model.metric(key)
                        .filter(m -> m.domain().equals(ds.domain()))
                        .flatMap(m -> java.util.Optional.ofNullable(m.defaultCaliber()))
                        .flatMap(model::caliber)
                        .filter(c -> c.status() == CaliberStatus.ACTIVE && c.metric().equals(key))
                        .isPresent();
        require(
                valid && model.datasetsOf(key).equals(List.of(ds.key())),
                "metricRefs",
                "指标必须已发布且只依赖所选数据集");
    }

    private static OntologyAsset resolve(
            SemanticModel model, @Nullable Ref ref, String domain, String path) {
        if (ref == null || ref.id() == null || ref.kind() == Kind.RELATION) {
            throw invalid(path, "请选择已发布的对象或事件");
        }
        return model.ontologyAsset(ref.id())
                .filter(a ->
                        a.kind() == ref.kind()
                                && a.revision() == ref.revision()
                                && a.domain().equals(domain))
                .orElseThrow(() -> invalid(path, "业务定义不可用或版本已变化，请重新选择"));
    }

    private static void checkRelation(OntologyAsset asset, SemanticModel model) {
        require(
                asset.dataset() == null
                        && asset.identityFields().isEmpty()
                        && asset.grain() == null
                        && asset.properties().isEmpty()
                        && asset.occurredAt() == null
                        && asset.subjects().isEmpty()
                        && asset.metricRefs().isEmpty(),
                "relation",
                "关系仅引用两端的业务定义，不能内嵌对象或事件字段");
        OntologyRelation r = asset.relation();
        if (r == null
                || r.cardinality() == null
                || r.timeBinding() == null
                || r.timeBinding().mode() == null) {
            throw invalid("relation", "请设置关系、基数和时间模式");
        }
        OntologyAsset source = resolve(model, r.source(), asset.domain(), "relation.source");
        OntologyAsset target = resolve(model, r.target(), asset.domain(), "relation.target");
        Dataset from = dataset(source, model);
        Dataset to = dataset(target, model);
        require(from.dataSource().equals(to.dataSource()), "relation", "首期只支持同一数据源的关系");
        checkKeys(source, target, from, to, r);
        checkTime(from, to, r.timeBinding());
    }

    private static void checkKeys(
            OntologyAsset source,
            OntologyAsset target,
            Dataset from,
            Dataset to,
            OntologyRelation relation) {
        List<OntologyKeyPair> pairs = relation.keyPairs();
        String path = "relation.keyPairs";
        require(!pairs.isEmpty(), path, "请选择关联键");
        List<String> left = pairs.stream().map(OntologyKeyPair::from).toList();
        List<String> right = pairs.stream().map(OntologyKeyPair::to).toList();
        unique(left, path, 16);
        unique(right, path, 16);
        for (OntologyKeyPair pair : pairs) {
            DatasetField a = keyField(from, pair.from(), path);
            DatasetField b = keyField(to, pair.to(), path);
            require(a.dataType().equalsIgnoreCase(b.dataType()), path, "关联字段类型不一致");
        }
        Mode mode = relation.timeBinding().mode();
        if (mode == Mode.AT_EVENT || mode == Mode.AS_OF) {
            // 历史维度按自然键加时间定位版本，不能用目标版本的唯一键替代自然键。
            require(
                    relation.cardinality() == Cardinality.MANY_TO_ONE,
                    "relation.cardinality",
                    "历史关系按多对一声明");
            return;
        }
        if (relation.cardinality() != Cardinality.MANY_TO_ONE) {
            require(left.equals(source.identityFields()), path, "请按顺序使用源对象的全部身份字段");
        }
        if (relation.cardinality() != Cardinality.ONE_TO_MANY) {
            require(right.equals(target.identityFields()), path, "请按顺序使用目标对象的全部身份字段");
        }
    }

    private static void checkTime(Dataset from, Dataset to, TimeBinding time) {
        String path = "relation.timeBinding";
        if (time.mode() == Mode.STATIC || time.mode() == Mode.VERSION_KEY) {
            require(
                    time.factTime() == null
                            && time.validFrom() == null
                            && time.validTo() == null
                            && time.zone() == null
                            && time.precision() == null,
                    path,
                    "静态或版本键关联不能设置时间区间");
            return;
        }
        text(time.zone(), path, 64);
        try {
            ZoneId.of(java.util.Objects.requireNonNull(time.zone()));
        } catch (DateTimeException ex) {
            throw invalid(path, "请填写有效时区");
        }
        require(
                "DATE".equals(time.precision()) || "TIMESTAMP".equals(time.precision()),
                path,
                "请选择日期或时间戳精度");
        checkPrecision(timeField(to, time.validFrom(), path), time);
        checkPrecision(timeField(to, time.validTo(), path), time);
        require(!java.util.Objects.equals(time.validFrom(), time.validTo()), path, "生效和失效时间不能相同");
        if (time.mode() == Mode.AT_EVENT) {
            checkPrecision(timeField(from, time.factTime(), path), time);
        } else {
            require(time.factTime() == null, path, "观察时点由查询指定");
        }
    }

    private static void checkPrecision(DatasetField f, TimeBinding time) {
        String type = f.dataType().toUpperCase(Locale.ROOT);
        boolean matches =
                "DATE".equals(time.precision())
                        ? type.equals("DATE")
                        : type.startsWith("TIMESTAMP") || type.startsWith("DATETIME");
        require(matches, "relation.timeBinding", "时间字段的精度与声明不符");
    }

    private static DatasetField timeField(Dataset ds, @Nullable String name, String path) {
        DatasetField field = field(ds, name, path);
        require(field.semanticType() == SemanticType.TIME, path, "请选择时间字段");
        return field;
    }

    private static DatasetField keyField(Dataset ds, String name, String path) {
        DatasetField field = field(ds, name, path);
        require(
                field.semanticType() != SemanticType.MEASURE
                        && field.semanticType() != null
                        && field.dataType() != null
                        && !field.dataType().isBlank(),
                path,
                "身份字段或关联键必须有明确类型且不能是度量");
        return field;
    }

    private static DatasetField field(Dataset ds, @Nullable String name, String path) {
        if (name == null) {
            throw invalid(path, "请选择字段");
        }
        key(name, path);
        return ds.field(name).orElseThrow(() -> invalid(path, "所选字段不可用"));
    }

    private static void unique(List<String> names, String path, int max) {
        require(
                names.size() <= max && new HashSet<>(names).size() == names.size(),
                path,
                "请检查数量上限并删除重复项");
    }

    private static void text(@Nullable String value, String path, int max) {
        require(
                value != null
                        && !value.isBlank()
                        && value.length() <= max
                        && value.codePoints().noneMatch(Character::isISOControl),
                path,
                "请填写有效内容且不超过 " + max + " 个字符");
    }

    private static void key(@Nullable String key, String path) {
        require(
                key != null && KEY.matcher(key).matches(),
                path,
                "标识须由小写字母开头，仅含小写字母、数字或下划线，最多 63 个字符");
    }

    private static void require(boolean condition, String path, String message) {
        if (!condition) {
            throw invalid(path, message);
        }
    }

    private static BiException invalid(String path, String message) {
        return new BiException(ErrorCode.INVALID_REQUEST, message, Map.of("field", path));
    }
}
