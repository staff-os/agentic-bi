package io.staffos.semantic;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.common.Scope;
import io.staffos.semantic.model.Dataset;
import io.staffos.semantic.model.Enums.CaliberStatus;
import io.staffos.semantic.model.Enums.Cardinality;
import io.staffos.semantic.model.Enums.VerifiedQueryStatus;
import io.staffos.semantic.model.FieldFilter;
import io.staffos.semantic.model.SemanticModel;
import io.staffos.semantic.model.UserMemory;
import io.staffos.semantic.service.CaliberGovernance;
import io.staffos.semantic.service.CaliberResolver;
import io.staffos.semantic.service.CaliberResolver.Source;
import io.staffos.semantic.service.ConflictArbiter;
import io.staffos.semantic.service.ConflictArbiter.Claim;
import io.staffos.semantic.service.ConflictArbiter.Outcome;
import io.staffos.semantic.service.InMemorySemanticRepository;
import io.staffos.semantic.service.SemanticModelException;
import io.staffos.semantic.service.SemanticModelLoader;
import io.staffos.semantic.service.SemanticSearch;
import io.staffos.semantic.service.SemanticSearch.Kind;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

class SemanticModelTest {
    private final SemanticModel model = DemoModel.load();
    private final CaliberResolver resolver = new CaliberResolver();

    @Test
    void demoModelLoadsAndIndexes() {
        assertThat(model.metric("gmv")).isPresent();
        assertThat(model.calibersOf("gmv")).extracting("id").containsExactly("gmv@v1", "gmv@v2");
        assertThat(model.dataset("ds_trade").orElseThrow().fieldForDimension("area")).isPresent();
        assertThat(model.verifiedQueries()).hasSize(2);
        assertThat(model.verifiedQuery("vq_channel_gmv_last_week").orElseThrow().metrics())
                .containsExactly("gmv");
        assertThat(model.table("warehouse", "FCT_TRADE_DI")).isPresent();
        assertThat(model.dimension("area").orElseThrow().normalize("华东大区")).isEqualTo("华东");
    }

    private SemanticModel withField(Dataset.DatasetField extra) {
        Dataset d = model.dataset("ds_trade").orElseThrow();
        List<Dataset.DatasetField> fields = new java.util.ArrayList<>(d.fields());
        fields.add(extra);
        return model.toBuilder()
                .putDataset(
                        new Dataset(
                                d.key(),
                                d.name(),
                                d.domain(),
                                d.type(),
                                d.grain(),
                                d.dataSource(),
                                d.baseTable(),
                                d.baseAlias(),
                                d.joins(),
                                d.timeField(),
                                d.freshnessSla(),
                                fields,
                                d.baseSql(),
                                null,
                                List.of()))
                .build();
    }

    @Test
    void calculatedFieldsMayOnlyReadTheDatasetsTables() {
        var net =
                new Dataset.DatasetField(
                        "net",
                        "(f.pay_amount - f.refund_amount)",
                        "DECIMAL",
                        io.staffos.semantic.model.Enums.SemanticType.MEASURE,
                        0,
                        null,
                        "净收入",
                        List.of("f"));
        assertThat(net.calculated()).isTrue();
        assertThat(net.alias()).isEqualTo("f");
        assertThat(model.dataset("ds_trade").orElseThrow().fields())
                .noneMatch(Dataset.DatasetField::calculated);
        new io.staffos.semantic.service.SemanticModelValidator().validate(withField(net));

        var foreign =
                new Dataset.DatasetField(
                        "x",
                        "(z.a + 1)",
                        "DECIMAL",
                        io.staffos.semantic.model.Enums.SemanticType.MEASURE,
                        0,
                        null,
                        "x",
                        List.of("z"));
        var injected =
                new Dataset.DatasetField(
                        "y",
                        "(f.pay_amount); DROP TABLE t",
                        "DECIMAL",
                        io.staffos.semantic.model.Enums.SemanticType.MEASURE,
                        0,
                        null,
                        "y",
                        List.of("f"));
        for (var bad : List.of(foreign, injected)) {
            assertThatThrownBy(() ->
                            new io.staffos.semantic.service.SemanticModelValidator()
                                    .validate(withField(bad)))
                    .isInstanceOf(SemanticModelException.class)
                    .hasMessageContaining("calculated field " + bad.key());
        }
    }

    @Test
    void caliberPriorityIsExplicitThenPersonalThenDefault() {
        assertThat(resolver.resolve(model, "pay_cvr", "pay_cvr@v1", "alice").source())
                .isEqualTo(Source.EXPLICIT);
        assertThat(resolver.resolve(model, "pay_cvr", null, "alice").caliber().id())
                .isEqualTo("pay_cvr@v2");
        SemanticModel withMemory =
                model.toBuilder()
                        .putUserMemory(
                                new UserMemory("alice", Map.of("pay_cvr", "pay_cvr@v1"), Map.of()))
                        .build();
        var personal = resolver.resolve(withMemory, "pay_cvr", null, "alice");
        assertThat(personal.source()).isEqualTo(Source.PERSONAL);
        assertThat(personal.caliber().id()).isEqualTo("pay_cvr@v1");
        assertThat(resolver.resolve(withMemory, "pay_cvr", null, "bob").source())
                .isEqualTo(Source.DEFAULT);
    }

    @Test
    void retiredOrForeignCaliberIsRejectedWithCode() {
        assertThatThrownBy(() -> resolver.resolve(model, "gmv", "gmv@v1", "alice"))
                .isInstanceOf(BiException.class)
                .extracting(e -> ((BiException) e).code())
                .isEqualTo(ErrorCode.CALIBER_CONFLICT);
        assertThatThrownBy(() -> resolver.resolve(model, "gmv", "pay_cvr@v2", "alice"))
                .extracting(e -> ((BiException) e).code())
                .isEqualTo(ErrorCode.UNKNOWN_FIELD);
        assertThatThrownBy(() -> resolver.resolve(model, "nope", null, "alice"))
                .extracting(e -> ((BiException) e).code())
                .isEqualTo(ErrorCode.UNKNOWN_FIELD);
    }

    @Test
    void searchFindsSynonymsAliasesAndRespectsDomains() {
        var search = new SemanticSearch();
        Scope alice = DemoModel.analyst("华东");
        var hits = search.search(model, "成交额", alice);
        assertThat(hits)
                .first()
                .satisfies(h -> {
                    assertThat(h.key()).isEqualTo("gmv");
                    assertThat(h.matchedOn()).isEqualTo("synonym");
                    assertThat(h.exact()).isTrue();
                });
        assertThat(search.search(model, "库存", alice)).noneMatch(h -> h.key().equals("stock_qty"));
        Scope supply = new Scope("t1", "w1", "s", Set.of("supply_analyst"), Map.of(), 1);
        assertThat(search.search(model, "库存", supply)).anyMatch(h -> h.key().equals("stock_qty"));

        var mentions = search.mentions(model, "上周华东区各渠道的支付转化率", alice);
        assertThat(mentions)
                .extracting(h -> h.kind() + ":" + h.key() + ":" + h.value())
                .contains("METRIC:pay_cvr:", "DIMENSION_VALUE:area:华东", "DIMENSION:channel:");
        // "转化率" is inside "支付转化率" and must not produce a second, shorter hit
        assertThat(mentions.stream().filter(h -> h.kind() == Kind.METRIC)).hasSize(1);
    }

    @Test
    void validatorRejectsFanOutJoinsAndBadReferences() {
        Dataset ds = model.dataset("ds_trade").orElseThrow();
        Dataset fanOut =
                new Dataset(
                        "ds_bad",
                        ds.name(),
                        ds.domain(),
                        ds.type(),
                        ds.grain(),
                        ds.dataSource(),
                        ds.baseTable(),
                        ds.baseAlias(),
                        List.of(
                                new Dataset.Join(
                                        "dim_region",
                                        "r",
                                        "f.region_code = r.region_code",
                                        Cardinality.ONE_TO_MANY)),
                        "dt",
                        ds.freshnessSla(),
                        ds.fields(),
                        null,
                        null,
                        List.of());
        var repo = new InMemorySemanticRepository(model);
        assertThatThrownBy(() -> repo.update(b -> b.datasets(List.of(fanOut))))
                .isInstanceOf(SemanticModelException.class)
                .hasMessageContaining("one-to-many");
        assertThat(repo.current().dataset("ds_bad")).isEmpty();
    }

    @Test
    void loaderRejectsUnknownSections() {
        var in =
                new java.io.ByteArrayInputStream(
                        "unknownSection: 1\n".getBytes(java.nio.charset.StandardCharsets.UTF_8));
        assertThatThrownBy(() -> new SemanticModelLoader().load(List.of(in)))
                .isInstanceOf(RuntimeException.class);
        assertThat(SemanticModelLoader.questionHash("上周 各渠道的GMV？"))
                .isEqualTo(SemanticModelLoader.questionHash("上周各渠道的gmv"));
    }

    @Test
    void caliberLifecycleCreatesVersionsFlagsVerifiedQueriesAndRollsBack() {
        var repo = new InMemorySemanticRepository(model);
        var gov =
                new CaliberGovernance(
                        repo, List.of((metric, tenant) -> List.of("dashboard:trade-overview")));
        var draft =
                gov.draftFromDefault(
                        "gmv",
                        List.of(
                                new FieldFilter("is_test_account", "eq", List.of(0)),
                                new FieldFilter("channel", "ne", List.of("线下"))),
                        "线上经营口径");
        assertThat(draft.id()).isEqualTo("gmv@v3");
        assertThat(draft.status()).isEqualTo(CaliberStatus.DRAFT);
        gov.assertEditable(draft.id());
        assertThatThrownBy(() -> gov.assertEditable("gmv@v2"))
                .extracting(e -> ((BiException) e).code())
                .isEqualTo(ErrorCode.CONFLICT);
        assertThatThrownBy(() -> gov.approve(draft.id(), DemoModel.steward()))
                .hasMessageContaining("only review versions");
        gov.submit(draft.id());
        assertThatThrownBy(() -> gov.approve(draft.id(), DemoModel.analyst("华东")))
                .extracting(e -> ((BiException) e).code())
                .isEqualTo(ErrorCode.PERMISSION_DENIED);
        var impact = gov.approve(draft.id(), DemoModel.steward());
        assertThat(impact.verifiedQueries()).containsExactly("vq_channel_gmv_last_week");
        assertThat(impact.assets()).containsExactly("dashboard:trade-overview");
        assertThat(repo.current().metric("gmv").orElseThrow().defaultCaliber()).isEqualTo("gmv@v3");
        assertThat(repo.current().verifiedQuery("vq_channel_gmv_last_week").orElseThrow().status())
                .isEqualTo(VerifiedQueryStatus.NEEDS_REVIEW);
        assertThatThrownBy(() -> gov.retire("gmv@v3", DemoModel.steward()))
                .hasMessageContaining("is the default");
        assertThat(gov.rollback("gmv", DemoModel.steward()).id()).isEqualTo("gmv@v2");
        assertThat(gov.retire("gmv@v3", DemoModel.steward()).status())
                .isEqualTo(CaliberStatus.RETIRED);
        assertThat(repo.current().version()).isGreaterThan(model.version());
    }

    @Test
    void ownedVerifiedQueriesStayInTheirTenantAndDisabledOnesStayDisabled() {
        var shared = model.verifiedQuery("vq_channel_gmv_last_week").orElseThrow();
        var repo = new InMemorySemanticRepository(model);
        repo.update(b ->
                b.putVerifiedQuery(owned(shared, "vq_t1", "t1", VerifiedQueryStatus.ACTIVE))
                        .putVerifiedQuery(owned(shared, "vq_t2", "t2", VerifiedQueryStatus.ACTIVE))
                        .putVerifiedQuery(
                                owned(shared, "vq_off", "t1", VerifiedQueryStatus.DISABLED)));
        assertThat(repo.current().verifiedQueries("t1"))
                .extracting(q -> q.id())
                .contains("vq_channel_gmv_last_week", "vq_t1", "vq_off")
                .doesNotContain("vq_t2");
        var gov = new CaliberGovernance(repo, List.of());
        assertThat(gov.impact("gmv", "t1").verifiedQueries())
                .containsExactly("vq_channel_gmv_last_week", "vq_t1");
        var draft = gov.draftFromDefault("gmv", List.of(), "全量口径");
        gov.submit(draft.id());
        gov.approve(draft.id(), DemoModel.steward());
        // The metric is shared, so every tenant's questions on it go back to review.
        for (String id : List.of("vq_channel_gmv_last_week", "vq_t1", "vq_t2")) {
            assertThat(repo.current().verifiedQuery(id).orElseThrow().status())
                    .isEqualTo(VerifiedQueryStatus.NEEDS_REVIEW);
        }
        assertThat(repo.current().verifiedQuery("vq_off").orElseThrow().disabled()).isTrue();
    }

    private static io.staffos.semantic.model.VerifiedQuery owned(
            io.staffos.semantic.model.VerifiedQuery q,
            String id,
            String tenant,
            VerifiedQueryStatus status) {
        return new io.staffos.semantic.model.VerifiedQuery(
                id,
                tenant + " 的问句 " + id,
                SemanticModelLoader.questionHash(tenant + id),
                q.query(),
                q.metrics(),
                q.dimensions(),
                "sam",
                0,
                q.lastVerified(),
                status,
                tenant);
    }

    @Test
    void arbiterOutcomes() {
        var a = new ConflictArbiter();
        Claim old = new Claim("metric:gmv", "x", 0.6, true);
        assertThat(a.decide(null, old)).isEqualTo(Outcome.SUPERSEDE);
        assertThat(a.decide(old, new Claim("metric:gmv", "x", 0.9, false))).isEqualTo(Outcome.NOOP);
        assertThat(a.decide(old, new Claim("metric:gmv", "y", 0.85, false)))
                .isEqualTo(Outcome.SUPERSEDE);
        assertThat(a.decide(old, new Claim("metric:gmv", "y", 0.7, true)))
                .isEqualTo(Outcome.CONTRADICTS);
        assertThat(a.decide(old, new Claim("metric:gmv", "y", 0.7, false)))
                .isEqualTo(Outcome.PENDING_REVIEW);
        assertThatThrownBy(() -> a.decide(old, new Claim("metric:x", "y", 1, true)))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
