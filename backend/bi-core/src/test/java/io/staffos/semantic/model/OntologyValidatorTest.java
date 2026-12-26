package io.staffos.semantic.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.staffos.common.BiException;
import io.staffos.semantic.DemoModel;
import io.staffos.semantic.model.Dataset.DatasetField;
import io.staffos.semantic.model.Enums.Cardinality;
import io.staffos.semantic.model.Enums.SemanticType;
import io.staffos.semantic.model.OntologyAsset.Kind;
import io.staffos.semantic.model.OntologyAsset.Mode;
import io.staffos.semantic.model.OntologyAsset.OntologyKeyPair;
import io.staffos.semantic.model.OntologyAsset.OntologyRelation;
import io.staffos.semantic.model.OntologyAsset.Property;
import io.staffos.semantic.model.OntologyAsset.Ref;
import io.staffos.semantic.model.OntologyAsset.TimeBinding;
import io.staffos.semantic.model.SemanticModel.Owned;
import io.staffos.semantic.service.InMemorySemanticRepository;
import io.staffos.semantic.service.OntologyValidator;
import io.staffos.semantic.service.SemanticModelException;
import io.staffos.semantic.service.SemanticModelValidator;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class OntologyValidatorTest {
    private static final SemanticModel BASE = DemoModel.load();
    private static final List<String> IDENTITY = List.of("province", "channel", "dt");
    private static final Property AMOUNT =
            new Property("amount", "pay_amount", SemanticType.MEASURE, "回款金额", "CNY");
    private static final OntologyAsset OBJECT = object(IDENTITY, List.of(AMOUNT), List.of("gmv"));
    private static final Ref SUBJECT = new Ref(Kind.OBJECT, OBJECT.id(), OBJECT.revision());
    private static final OntologyAsset EVENT = event("dt", SUBJECT);
    private static final Ref FROM = new Ref(Kind.EVENT, EVENT.id(), EVENT.revision());
    private static final TimeBinding STATIC =
            new TimeBinding(Mode.STATIC, null, null, null, null, null);
    private static final SemanticModel MODEL =
            BASE.toBuilder().putOntologyAsset(OBJECT, "a").putOntologyAsset(EVENT, "a").build();

    private static OntologyAsset object(
            List<String> keys, List<Property> props, List<String> metrics) {
        return new OntologyAsset(
                "obj",
                1,
                Kind.OBJECT,
                "trade",
                "销售对象",
                "trade",
                "admin",
                "ds_trade",
                keys,
                "省份 × 渠道 × 日",
                props,
                null,
                List.of(),
                metrics,
                null,
                null);
    }

    private static OntologyAsset event(String date, Ref ref) {
        return new OntologyAsset(
                "event",
                2,
                Kind.EVENT,
                "trade",
                "支付事件",
                "trade",
                "admin",
                "ds_trade",
                IDENTITY,
                "省份 × 渠道 × 日",
                List.of(),
                date,
                List.of(ref),
                List.of(),
                null,
                null);
    }

    private static OntologyAsset relation(List<OntologyKeyPair> pairs, TimeBinding time) {
        return new OntologyAsset(
                "rel",
                3,
                Kind.RELATION,
                "trade",
                "发生地",
                "trade",
                "admin",
                null,
                List.of(),
                null,
                List.of(),
                null,
                List.of(),
                List.of(),
                new OntologyRelation(FROM, SUBJECT, pairs, Cardinality.MANY_TO_ONE, false, time),
                null);
    }

    private static List<OntologyKeyPair> pairs() {
        return IDENTITY.stream().map(k -> new OntologyKeyPair(k, k)).toList();
    }

    private static void rejected(OntologyAsset a, SemanticModel model, String field) {
        assertThatThrownBy(() -> OntologyValidator.validate(a, model))
                .isInstanceOfSatisfying(
                        BiException.class,
                        e -> assertThat(e.details()).containsEntry("field", field));
    }

    @Test
    void keepsIdentityOrderImmutableAndAllowsSameLabelsAcrossTenants() {
        List<String> ids = new ArrayList<>(IDENTITY);
        OntologyAsset other = object(ids, List.of(), List.of()).withIdentity("other", 2);
        ids.clear();
        assertThat(other.identityFields()).containsExactlyElementsOf(IDENTITY);
        var asset = relation(pairs(), STATIC);
        var all =
                MODEL.toBuilder().putOntologyAsset(other, "b").putOntologyAsset(asset, "a").build();
        new SemanticModelValidator().validate(all);
        assertThat(all.forTenant("a").ontologyAssets()).containsExactly(OBJECT, EVENT, asset);
        assertThat(all.forTenant("b").ontologyAssets()).containsExactly(other);
        assertThat(all.forTenant("b").owners()).doesNotContainKey("ontology:obj");
        assertThat(all.forTenant("a").ontologyAsset("other")).isEmpty();
        assertThat(all.forTenant("c").ontologyAssets()).isEmpty();
        assertThat(all.forTenant("a").has(Owned.ONTOLOGY, "obj")).isTrue();
        assertThat(asset.references()).containsExactly(FROM, SUBJECT);
        assertThat(all.toBuilder().build().ontologyAssets())
                .containsExactlyElementsOf(all.ontologyAssets());
        rejected(other, all.forTenant("a"), "key");
        assertThatThrownBy(
                        () -> all.toBuilder().putOntologyAsset(OBJECT.withIdentity("obj", 2), "b"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> all.toBuilder().putOntologyAsset(OBJECT, "a"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void hidesMissingOwnersAndIndirectReferencesEvenWithNoLegacyOwnerList() {
        var orphan = BASE.toBuilder().ontologyAssets(List.of(OBJECT)).build();
        assertThat(orphan.owner(Owned.ONTOLOGY, "obj")).contains(SemanticModel.NOBODY);
        for (String tenant : List.of("a", "b", "*", "")) {
            assertThat(orphan.forTenant(tenant).ontologyAssets()).isEmpty();
        }
        var all =
                MODEL.toBuilder()
                        .putOntologyAsset(relation(pairs(), STATIC), "a")
                        .own(Owned.ONTOLOGY, OBJECT.id(), "b")
                        .build();
        assertThat(all.forTenant("a").ontologyAssets()).isEmpty();
        assertThat(all.forTenant("b").ontologyAssets()).containsExactly(OBJECT);
        rejected(EVENT, all.forTenant("a"), "subjects");
        assertThatThrownBy(() -> new SemanticModelValidator().validate(all))
                .isInstanceOf(SemanticModelException.class)
                .hasMessageNotContaining(OBJECT.label());
    }

    @Test
    void invalidatesMissingDatasetsFieldsAndOutdatedReferencesWithoutChangingPublishedVersion() {
        var repo = new InMemorySemanticRepository(MODEL);
        assertThatThrownBy(() ->
                        repo.update(b -> b.putOntologyAsset(OBJECT.withIdentity("obj", 2), "a")))
                .isInstanceOf(SemanticModelException.class);
        Dataset ds = MODEL.dataset("ds_trade").orElseThrow();
        // 保留金额字段的物理来源，但更改语义类型，旧属性绑定不能悄悄变更。
        var changed =
                ds.withFields(
                        ds.fields().stream()
                                .map(f ->
                                        !f.key().equals("pay_amount")
                                                ? f
                                                : new DatasetField(
                                                        f.key(),
                                                        f.expr(),
                                                        f.dataType(),
                                                        SemanticType.DIMENSION,
                                                        f.sensitivity(),
                                                        f.dimension(),
                                                        f.description()))
                                .toList());
        assertThatThrownBy(() -> repo.update(b -> b.putDataset(changed)))
                .isInstanceOf(SemanticModelException.class)
                .hasMessageContaining("业务定义");
        assertThat(repo.current()).isSameAs(MODEL);
        assertThat(
                        MODEL.toBuilder()
                                .own(Owned.DATASET, "ds_trade", "b")
                                .build()
                                .forTenant("a")
                                .ontologyAssets())
                .isEmpty();
        assertThat(
                        MODEL.toBuilder()
                                .own(Owned.METRIC, "gmv", "b")
                                .build()
                                .forTenant("a")
                                .ontologyAssets())
                .isEmpty();
        rejected(event("dt", new Ref(Kind.OBJECT, "obj", 5)), MODEL, "subjects");
        rejected(event("dt", new Ref(Kind.EVENT, "event", 2)), MODEL, "subjects");
        rejected(event("channel", SUBJECT), MODEL, "occurredAt");
    }

    @Test
    void disablingMetricIsImmediateAndPreventsResubmission() {
        var repo = new InMemorySemanticRepository(MODEL);
        var metric = MODEL.metric("gmv").orElseThrow();
        var next = repo.update(b -> b.putMetric(metric.governed(metric.owner(), true)));
        rejected(OBJECT, next.forTenant("a"), "metricRefs");
    }

    @Test
    void rejectsDuplicateMissingOrIncompatibleBindings() {
        rejected(object(List.of(), List.of(), List.of()), BASE, "identityFields");
        rejected(object(List.of("dt", "dt"), List.of(), List.of()), BASE, "identityFields");
        rejected(object(List.of("pay_amount"), List.of(), List.of()), BASE, "identityFields");
        rejected(object(List.of("f.dt"), List.of(), List.of()), BASE, "identityFields");
        rejected(object(IDENTITY, List.of(AMOUNT, AMOUNT), List.of()), BASE, "properties.id");
        rejected(
                object(
                        IDENTITY,
                        List.of(new Property("x", "dt", SemanticType.MEASURE, "时间", "日")),
                        List.of()),
                BASE,
                "properties.semanticType");
        rejected(
                object(
                        IDENTITY,
                        List.of(new Property("x", "pay_amount", SemanticType.MEASURE, "金额", null)),
                        List.of()),
                BASE,
                "properties.unit");
        rejected(object(IDENTITY, List.of(), List.of("missing")), BASE, "metricRefs");
    }

    @Test
    void checksFullCompositeKeysInOrderAndRejectsTypeMismatch() {
        OntologyValidator.validate(relation(pairs(), STATIC), MODEL.forTenant("a"));
        String key = "relation.keyPairs";
        rejected(relation(pairs().reversed(), STATIC), MODEL, key);
        rejected(relation(pairs().subList(0, 1), STATIC), MODEL, key);
        rejected(relation(List.of(new OntologyKeyPair("dt", "province")), STATIC), MODEL, key);
        rejected(
                relation(pairs(), new TimeBinding(Mode.STATIC, "dt", null, null, null, null)),
                MODEL,
                "relation.timeBinding");
    }

    @Test
    void checksHistoryUsesSeparateTimeFieldsTypedInTheSamePrecision() {
        var ds = MODEL.dataset("ds_trade").orElseThrow();
        List<DatasetField> fields = new ArrayList<>(ds.fields());
        fields.add(
                new DatasetField(
                        "valid_to", "f.valid_to", "date", SemanticType.TIME, 0, null, "失效日期"));
        var model = MODEL.toBuilder().putDataset(ds.withFields(fields)).build().forTenant("a");
        var key = List.of(new OntologyKeyPair("province", "province"));
        String path = "relation.timeBinding";
        OntologyValidator.validate(
                relation(
                        key,
                        new TimeBinding(
                                Mode.AT_EVENT, "dt", "dt", "valid_to", "Asia/Shanghai", "DATE")),
                model);
        OntologyValidator.validate(
                relation(key, new TimeBinding(Mode.AS_OF, null, "dt", "valid_to", "UTC", "DATE")),
                model);
        rejected(
                relation(key, new TimeBinding(Mode.AS_OF, "dt", "dt", "valid_to", "UTC", "DATE")),
                model,
                path);
        rejected(
                relation(
                        key,
                        new TimeBinding(Mode.AT_EVENT, "dt", "dt", "valid_to", "UTC", "TIMESTAMP")),
                model,
                path);
        rejected(
                relation(key, new TimeBinding(Mode.AT_EVENT, "dt", "dt", "dt", "UTC", "DATE")),
                model,
                path);
        rejected(
                relation(
                        key,
                        new TimeBinding(Mode.AT_EVENT, "dt", "dt", "valid_to", "missing", "DATE")),
                model,
                path);
        rejected(
                relation(
                        key, new TimeBinding(Mode.AT_EVENT, "dt", "dt", "valid_to", "UTC", "DATE")),
                MODEL,
                path);
    }
}
