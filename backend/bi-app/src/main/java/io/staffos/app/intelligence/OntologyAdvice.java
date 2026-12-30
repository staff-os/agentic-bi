package io.staffos.app.intelligence;

import io.staffos.app.intelligence.OntologyGovernance.OntologyDraft;
import io.staffos.app.intelligence.OntologyGovernance.OntologyEdit;
import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.common.Hashing;
import io.staffos.common.Scope;
import io.staffos.language.Vocabulary;
import io.staffos.metrics.Definition;
import io.staffos.metrics.MetricService;
import io.staffos.metrics.NewAtomic;
import io.staffos.modeling.GrainReview;
import io.staffos.modeling.MeasureBasis;
import io.staffos.modeling.ModelingService;
import io.staffos.semantic.model.Aggregation;
import io.staffos.semantic.model.Dataset;
import io.staffos.semantic.model.Dataset.DatasetField;
import io.staffos.semantic.model.Enums.Additivity;
import io.staffos.semantic.model.Enums.AggFunction;
import io.staffos.semantic.model.Enums.Cardinality;
import io.staffos.semantic.model.Enums.Polarity;
import io.staffos.semantic.model.Enums.SemanticType;
import io.staffos.semantic.model.OntologyAsset;
import io.staffos.semantic.model.OntologyAsset.Kind;
import io.staffos.semantic.model.OntologyAsset.Mode;
import io.staffos.semantic.model.OntologyAsset.OntologyKeyPair;
import io.staffos.semantic.model.OntologyAsset.OntologyRelation;
import io.staffos.semantic.model.OntologyAsset.Property;
import io.staffos.semantic.model.OntologyAsset.Ref;
import io.staffos.semantic.model.OntologyAsset.TimeBinding;
import io.staffos.semantic.model.SemanticModel;
import io.staffos.semantic.service.SemanticRepository;
import io.staffos.semantic.service.SemanticSearch;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 仅从授权目录和既有脱敏画像生成候选。用户选取后重新计算候选并比对版本。 */
@Service
public class OntologyAdvice {
    private static final Vocabulary LEXICON = Vocabulary.of("governance");

    public enum AdviceKind {
        OBJECT,
        PROPERTY,
        EVENT,
        RELATION,
        METRIC,
        CONCEPT
    }

    public record AdviceRequest(long rev) {}

    public record AdoptionRequest(
            long expectedRev,
            String candidateId,
            boolean confirmed,
            @Nullable String key,
            @Nullable String label,
            @Nullable String unit,
            @Nullable String phrase,
            @Nullable String positive,
            @Nullable String negative) {}

    public record Candidate(
            String candidateId,
            AdviceKind kind,
            String label,
            String key,
            String basis,
            String assumption,
            String counterexample,
            String verification,
            @Nullable String unit) {}

    public record Adopted(AdviceKind kind, String reference, @Nullable OntologyDraft draft) {}

    private record Choice(Candidate candidate, @Nullable OntologyAsset definition) {}

    private record Context(
            SemanticModel model,
            Scope scope,
            Dataset dataset,
            @Nullable OntologyDraft draft,
            List<DatasetField> fields,
            Map<String, String> profiles,
            GrainReview grain,
            Map<String, MeasureBasis> units) {
        Choice choice(
                AdviceKind kind,
                String key,
                String label,
                String evidence,
                String assumption,
                String negative,
                String verify,
                @Nullable String unit,
                @Nullable OntologyAsset asset) {
            String ref =
                    Hashing.sha256(
                            proof() + "|" + kind + "|" + key + "|" + label + "|" + evidence + "|"
                                    + asset);
            return new Choice(
                    new Candidate(
                            ref, kind, label, key, evidence, assumption, negative, verify, unit),
                    asset);
        }

        String proof() {
            return scope.tenant()
                    + "|"
                    + scope.userId()
                    + "|"
                    + scope.permissionFingerprint()
                    + "|"
                    + model.version()
                    + "|"
                    + dataset.key()
                    + "|"
                    + grain
                    + "|"
                    + (draft == null ? "new" : draft.id() + ":" + draft.rev());
        }
    }

    private static final Pattern SENSITIVE =
            Pattern.compile(
                    LEXICON.expand("(?i)phone|contact|email|mobile|id_?card|{{ontology.private}}"));
    private static final Pattern MONEY = Pattern.compile(LEXICON.expand("(?i){{ontology.amount}}"));
    private static final Pattern NON_SUM =
            Pattern.compile(LEXICON.expand("(?i){{ontology.nonAdditive}}"));
    private final OntologyGovernance governance;
    private final SemanticRepository semantics;
    private final HintGovernance hints;
    private final MetricService metrics;
    private final JdbcClient jdbc;
    private final ModelingService modeling;
    private final io.staffos.datasource.DataSourceService sources;
    private final io.staffos.query.acl.PermissionEngine permissions;

    public OntologyAdvice(
            OntologyGovernance governance,
            SemanticRepository semantics,
            HintGovernance hints,
            MetricService metrics,
            JdbcClient jdbc,
            ModelingService modeling,
            io.staffos.datasource.DataSourceService sources,
            io.staffos.query.acl.PermissionEngine permissions) {
        this.sources = sources;
        this.permissions = permissions;
        this.governance = governance;
        this.semantics = semantics;
        this.hints = hints;
        this.metrics = metrics;
        this.jdbc = jdbc;
        this.modeling = modeling;
    }

    /** 只读取统计数量，不读取字段样本、枚举原值或原 SQL。 */
    private Map<String, String> profiles(Scope scope, Dataset dataset) {
        if (dataset.baseTables().size() != 1
                || dataset.family() != null
                || !permissions.rowFilters(semantics.current(scope), dataset, scope).isEmpty()) {
            return Map.of();
        }
        String binding =
                ProfileBinding.of(sources.get(scope.tenant(), dataset.dataSource()), dataset);
        var result = new java.util.HashMap<String, String>();
        jdbc.sql(
                        """
                        SELECT column_name,sampled_rows,null_count,distinct_count FROM field_value_profile
                        WHERE tenant=? AND data_source=? AND table_name=? AND protected_column=FALSE AND binding_hash=?
                        """)
                .params(
                        scope.tenant(),
                        dataset.dataSource(),
                        dataset.baseTables().getFirst(),
                        binding)
                .query(rs -> {
                    result.put(
                            rs.getString("column_name"),
                            "已有画像覆盖 "
                                    + rs.getLong("sampled_rows")
                                    + " 行，空值 "
                                    + rs.getLong("null_count")
                                    + "，不同值 "
                                    + rs.getLong("distinct_count"));
                });
        return Map.copyOf(result);
    }

    private Context context(Scope scope, String id, long rev, boolean fromDataset) {
        OntologyCatalog.requireAccess(scope);
        var draft = fromDataset ? null : governance.draft(scope, id, rev);
        var model = semantics.current(scope);
        String key = draft == null ? id : draft.definition().dataset();
        if (key == null) {
            throw new BiException(ErrorCode.INVALID_REQUEST, "请选择对象或事件草稿");
        }
        var ds =
                model.dataset(key)
                        .filter(d -> SemanticSearch.visible(model, d.domain(), scope))
                        .orElseThrow(() -> new BiException(ErrorCode.NOT_FOUND, "没有可用的数据集"));
        var fields =
                ds.fields().stream()
                        .filter(f ->
                                f.sensitivity() < 2
                                        && OntologyCatalog.fieldVisible(model, f, scope)
                                        && !SENSITIVE
                                                .matcher(f.key() + " " + f.description())
                                                .find())
                        .toList();
        return new Context(
                model,
                scope,
                ds,
                draft,
                fields,
                profiles(scope, ds),
                modeling.publishedGrain(scope, ds),
                MeasureBasis.published(model, scope, ds));
    }

    public List<Candidate> suggestions(Scope scope, String id, long rev, boolean fromDataset) {
        return choices(context(scope, id, rev, fromDataset)).stream()
                .map(Choice::candidate)
                .toList();
    }

    private List<Choice> choices(Context c) {
        if (c.draft() == null) {
            return objects(c);
        }
        var draft = java.util.Objects.requireNonNull(c.draft()).definition();
        var result = new ArrayList<Choice>();
        addFields(c, draft, result);
        addEvents(c, draft, result);
        addRelations(c, draft, result);
        for (String metric : draft.metricRefs()) {
            var m = c.model().metric(metric).orElseThrow();
            if (HintGovernance.unit(m) != null) {
                String phrase = draft.label() + m.name();
                result.add(
                        c.choice(
                                AdviceKind.CONCEPT,
                                metric,
                                phrase,
                                "已绑定 " + m.name() + " · " + m.defaultCaliber(),
                                "请补充授权的脱敏短语和正反例",
                                "同名对象在不同业务域可能含义不同",
                                "作为新提案回放并双人审批",
                                m.unit(),
                                null));
            }
        }
        return List.copyOf(result);
    }

    private static void addFields(Context c, OntologyAsset draft, List<Choice> result) {
        for (var f : c.fields()) {
            String name =
                    f.description() == null || f.description().isBlank()
                            ? f.key()
                            : f.description();
            String proof = "已发布字段 " + f.key() + " · " + name + " · " + f.semanticType();
            var unit = c.units().get(f.key());
            if (unit != null) {
                proof += " · " + unit.explain();
            }
            if (f.key().equals(c.dataset().timeField())) {
                proof += " · 主时间";
            }
            String prefix = c.dataset().baseAlias() + ".";
            if (!f.calculated() && f.expr().startsWith(prefix)) {
                String summary = c.profiles().get(f.expr().substring(prefix.length()));
                if (summary != null) {
                    proof += " · " + summary;
                }
            }
            if (draft.properties().stream().noneMatch(p -> p.field().equals(f.key()))) {
                result.add(
                        c.choice(
                                AdviceKind.PROPERTY,
                                f.key(),
                                name,
                                proof,
                                "确认属性的业务含义和单位",
                                "同名字段可能分别记录含税和未税金额",
                                "核对字段字典和密级",
                                unit == null ? null : unit.unit(),
                                null));
            }
            if (f.semanticType() == SemanticType.MEASURE
                    && !f.calculated()
                    && (unit == null || unit.summable())
                    && MONEY.matcher(name + " " + f.key()).find()
                    && !NON_SUM.matcher(name + " " + f.key()).find()
                    && c.dataset().timeField() != null
                    && !c.dataset().timeField().isBlank()) {
                result.add(
                        c.choice(
                                AdviceKind.METRIC,
                                f.key(),
                                name + "合计",
                                proof + " · SUM(" + f.key() + ")",
                                "只按原始字段求和，请确认单位和可加性",
                                "退款、取消订单、期末余额可能需要其他口径",
                                "在指标中心核对过滤、试算并送审",
                                unit == null ? null : unit.unit(),
                                null));
            }
        }
    }

    private List<Choice> objects(Context c) {
        var ds = c.dataset();
        var ids =
                c.fields().stream()
                        .filter(f -> f.semanticType() == SemanticType.IDENTIFIER)
                        .map(DatasetField::key)
                        .toList();
        var proof = c.grain().evidence();
        if (!c.grain().codeManaged()
                && (proof == null
                        || !c.fields().stream()
                                .map(DatasetField::key)
                                .toList()
                                .containsAll(proof.fields()))) {
            return List.of();
        }
        var selected =
                proof != null
                        ? proof.fields()
                        : ids.size() == 1
                                ? ids
                                : c.fields().stream()
                                        .filter(f ->
                                                f.semanticType() == SemanticType.DIMENSION
                                                        || f.semanticType() == SemanticType.TIME)
                                        .map(DatasetField::key)
                                        .limit(8)
                                        .toList();
        if (selected.isEmpty()) {
            return List.of();
        }
        var asset =
                new OntologyAsset(
                        "",
                        0,
                        Kind.OBJECT,
                        generated("obj", ds.key()),
                        ds.name(),
                        ds.domain(),
                        c.scope().userId(),
                        ds.key(),
                        selected,
                        ds.grain(),
                        List.of(),
                        null,
                        List.of(),
                        List.of(),
                        null,
                        null);
        String basis = "主表粒度 " + ds.grain() + " · 候选身份 " + String.join(" + ", selected);
        if (proof != null) {
            basis +=
                    " · "
                            + proof.kind()
                            + " · 来源版本 "
                            + proof.sourceVersion()
                            + (proof.batchOnly() ? " · 仅当前文件批次非空且唯一" : " · 按数据库完整主键顺序");
            if (c.fields().stream().anyMatch(f -> f.key().equals(ds.timeField()))) {
                basis += " · 主时间 " + ds.timeField();
            }
        }
        return List.of(
                c.choice(
                        AdviceKind.OBJECT,
                        asset.key(),
                        asset.label(),
                        basis,
                        "需人工确认身份键，当前未扫描原始行",
                        "样本不重复并不能证明全量唯一",
                        "保存到草稿后核对键及命名空间",
                        null,
                        asset));
    }

    private static String generated(String prefix, String key) {
        String text = prefix + "_" + key.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9_]", "_");
        return text.length() <= 63
                ? text
                : text.substring(0, 51) + "_" + Hashing.sha256(key).substring(0, 10);
    }

    private static Ref ref(OntologyAsset a) {
        return new Ref(a.kind(), a.id(), a.revision());
    }

    private void addEvents(Context c, OntologyAsset object, List<Choice> out) {
        if (object.kind() != Kind.OBJECT
                || c.model()
                        .ontologyAsset(object.id())
                        .filter(a -> a.revision() == object.revision())
                        .isEmpty()) {
            return;
        }
        for (var f : c.fields()) {
            if (f.semanticType() != SemanticType.TIME) {
                continue;
            }
            String label = object.label() + "事件";
            var asset =
                    new OntologyAsset(
                            "",
                            0,
                            Kind.EVENT,
                            generated("event", object.key() + "_" + f.key()),
                            label,
                            object.domain(),
                            object.stewardRef(),
                            object.dataset(),
                            object.identityFields(),
                            object.grain(),
                            List.of(),
                            f.key(),
                            List.of(ref(object)),
                            object.metricRefs(),
                            null,
                            null);
            out.add(
                    c.choice(
                            AdviceKind.EVENT,
                            asset.key(),
                            label,
                            "事件发生时间候选 " + f.key() + "，主体 " + object.label(),
                            "确认实际发生时间及每笔事件标识",
                            "登记时间可能晚于业务发生时间",
                            "核对事件粒度与冲销规则",
                            null,
                            asset));
        }
    }

    private void addRelations(Context c, OntologyAsset source, List<Choice> out) {
        if (c.model()
                .ontologyAsset(source.id())
                .filter(a -> a.revision() == source.revision())
                .isEmpty()) {
            return;
        }
        for (var target : c.model().ontologyAssets()) {
            if (target.kind() != Kind.OBJECT
                    || target.id().equals(source.id())
                    || !target.domain().equals(source.domain())
                    || !OntologyCatalog.visible(c.model(), c.scope(), target)) {
                continue;
            }
            var to = c.model().dataset(target.dataset()).orElseThrow();
            if (!to.dataSource().equals(c.dataset().dataSource())) {
                continue;
            }
            List<OntologyKeyPair> pairs = new ArrayList<>();
            for (String key : target.identityFields()) {
                var targetField = to.field(key).orElseThrow();
                var matches =
                        c.fields().stream()
                                .filter(f ->
                                        f.key().equals(key)
                                                || f.dimension() != null
                                                        && java.util.Objects.equals(
                                                                f.dimension(),
                                                                targetField.dimension()))
                                .filter(f -> f.dataType().equalsIgnoreCase(targetField.dataType()))
                                .toList();
                if (matches.size() != 1) {
                    break;
                }
                pairs.add(new OntologyKeyPair(matches.getFirst().key(), key));
            }
            if (pairs.size() != target.identityFields().size()) {
                continue;
            }
            var relation =
                    new OntologyRelation(
                            ref(source),
                            ref(target),
                            pairs,
                            Cardinality.MANY_TO_ONE,
                            false,
                            new TimeBinding(Mode.STATIC, null, null, null, null, null));
            String label = source.label() + "关联" + target.label();
            var asset =
                    new OntologyAsset(
                            "",
                            0,
                            Kind.RELATION,
                            generated("link", source.key() + "_" + target.key()),
                            label,
                            source.domain(),
                            source.stewardRef(),
                            null,
                            List.of(),
                            null,
                            List.of(),
                            null,
                            List.of(),
                            List.of(),
                            relation,
                            null);
            out.add(
                    c.choice(
                            AdviceKind.RELATION,
                            asset.key(),
                            label,
                            "已发布身份键与同源字段类型一致 · " + String.join(" + ", target.identityFields()),
                            "尚未证明全量匹配和编码体系一致",
                            "重复历史版本会放大金额",
                            "验证全量键、历史有效期及独立控制数",
                            null,
                            asset));
        }
    }

    @Transactional
    public Adopted adopt(Scope scope, String id, boolean fromDataset, AdoptionRequest request) {
        if (!request.confirmed()) {
            throw new BiException(ErrorCode.INVALID_REQUEST, "请先确认建议中的假设");
        }
        Context c = context(scope, id, request.expectedRev(), fromDataset);
        var choice =
                choices(c).stream()
                        .filter(item ->
                                item.candidate().candidateId().equals(request.candidateId()))
                        .findFirst()
                        .orElseThrow(() -> new BiException(ErrorCode.CONFLICT, "建议或目录已变化，请重新获取"));
        var advice = choice.candidate();
        if ((advice.kind() == AdviceKind.PROPERTY || advice.kind() == AdviceKind.METRIC)
                && c.units().containsKey(advice.key())
                && !c.units().get(advice.key()).accepts(required(request.unit(), 24))) {
            throw new BiException(ErrorCode.INVALID_REQUEST, "单位与当前可见的发布口径不一致，请核对币种、倍率和计价基准");
        }
        if (advice.kind() == AdviceKind.METRIC) {
            return metric(c, advice, request);
        }
        if (advice.kind() == AdviceKind.CONCEPT) {
            return concept(c, advice, request);
        }
        boolean property = advice.kind() == AdviceKind.PROPERTY;
        OntologyAsset a =
                property
                        ? property(c, advice, request)
                        : java.util.Objects.requireNonNull(choice.definition());
        var draft =
                governance.save(
                        scope,
                        property ? id : null,
                        new OntologyEdit(property ? request.expectedRev() : null, a));
        return new Adopted(advice.kind(), draft.id(), draft);
    }

    private static String required(@Nullable String value, int max) {
        if (value == null
                || value.isBlank()
                || value.length() > max
                || value.chars().anyMatch(Character::isISOControl)) {
            throw new BiException(ErrorCode.INVALID_REQUEST, "请补全建议的确认内容");
        }
        return value.strip();
    }

    private OntologyAsset property(Context c, Candidate advice, AdoptionRequest req) {
        var a = java.util.Objects.requireNonNull(c.draft()).definition();
        var f = c.dataset().field(advice.key()).orElseThrow();
        var properties = new ArrayList<>(a.properties());
        properties.add(
                new Property(
                        generated("p", f.key()),
                        f.key(),
                        f.semanticType(),
                        required(req.label(), 80),
                        f.semanticType() == SemanticType.MEASURE
                                ? required(req.unit(), 24)
                                : null));
        return new OntologyAsset(
                a.id(),
                a.revision(),
                a.kind(),
                a.key(),
                a.label(),
                a.domain(),
                a.stewardRef(),
                a.dataset(),
                a.identityFields(),
                a.grain(),
                properties,
                a.occurredAt(),
                a.subjects(),
                a.metricRefs(),
                null,
                a.profile());
    }

    private Adopted metric(Context c, Candidate advice, AdoptionRequest req) {
        String key = required(req.key(), 63);
        var sum =
                new Definition(
                        new Aggregation(AggFunction.SUM, advice.key()),
                        null,
                        null,
                        List.of(),
                        c.dataset().timeField(),
                        Additivity.ADDITIVE,
                        null);
        var proposed =
                new NewAtomic(
                        key,
                        required(req.label(), 50),
                        List.of(),
                        "业务对象字段求和，待复核",
                        c.dataset().key(),
                        required(req.unit(), 24),
                        "number",
                        Polarity.HIGHER_BETTER,
                        sum,
                        "来自业务对象建模建议，待复核单位和筛选条件");
        var draft = metrics.draftAtomic(c.scope(), proposed);
        return new Adopted(AdviceKind.METRIC, draft.caliberId(), null);
    }

    private Adopted concept(Context c, Candidate advice, AdoptionRequest req) {
        var edit =
                new HintGovernance.Edit(
                        "",
                        required(req.label(), 40),
                        advice.key(),
                        "按绑定指标的已发布口径计算",
                        "业务对象建议",
                        List.of(required(req.phrase(), 40)),
                        List.of(required(req.positive(), 120)),
                        List.of(required(req.negative(), 120)),
                        true);
        var draft =
                new HintGovernance.DraftRequest(
                        advice.candidateId().substring(0, 32),
                        hints.workspace(c.scope()).version(),
                        0,
                        edit);
        var proposed = hints.save(c.scope(), null, draft);
        return new Adopted(AdviceKind.CONCEPT, proposed.id(), null);
    }
}
