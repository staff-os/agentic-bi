package io.staffos.modeling;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.datasource.JoinCheck;
import io.staffos.datasource.TablePreview;
import io.staffos.modeling.DatasetSpec.AggSpec;
import io.staffos.modeling.DatasetSpec.FieldSpec;
import io.staffos.modeling.DatasetSpec.FilterSpec;
import io.staffos.modeling.DatasetSpec.JoinSpec;
import io.staffos.modeling.DatasetSpec.MetricSpec;
import io.staffos.modeling.ModelingService.CreateRequest;
import io.staffos.modeling.ModelingService.JoinSuggestion;
import io.staffos.query.protocol.SemanticQuery;
import io.staffos.query.protocol.TimeSpec;
import io.staffos.query.result.QueryResult;
import io.staffos.semantic.model.Enums.Additivity;
import io.staffos.semantic.model.Enums.AggFunction;
import io.staffos.semantic.model.Enums.JoinType;
import io.staffos.semantic.model.Enums.Polarity;
import io.staffos.semantic.model.Enums.SemanticType;
import io.staffos.semantic.model.SemanticModel;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class ModelingServiceTest {
    private final ModelingFixture fx = new ModelingFixture();

    @AfterEach
    void close() {
        fx.close();
    }

    private DatasetRecord createTraffic() {
        return fx.service.create(
                ModelingFixture.TENANT,
                "sam",
                new CreateRequest(
                        "traffic_daily", "流量渠道日汇总", null, "trade", "warehouse", "fct_traffic_di"));
    }

    private static MetricSpec sum(String key, String name, String field) {
        return new MetricSpec(
                key,
                name,
                List.of(),
                "",
                new AggSpec(AggFunction.SUM, field),
                null,
                null,
                List.of(),
                Additivity.ADDITIVE,
                "次",
                "number",
                Polarity.HIGHER_BETTER,
                null);
    }

    private static MetricSpec bounceRate() {
        return new MetricSpec(
                "bounce_rate",
                "跳出率",
                List.of("跳失率"),
                "跳出访客数 / 访客数",
                null,
                new AggSpec(AggFunction.SUM, "bounce_cnt"),
                new AggSpec(AggFunction.SUM, "visitor_cnt"),
                List.of(),
                Additivity.NON_ADDITIVE,
                "%",
                "percent",
                Polarity.LOWER_BETTER,
                null);
    }

    /** The traffic dataset joined to dim_region with two metrics, saved. */
    private DatasetRecord modeled() {
        DatasetRecord r = createTraffic();
        JoinSuggestion s =
                fx.service.suggestJoin(
                        ModelingFixture.TENANT, "traffic_daily", r.draft(), "dim_region");
        List<JoinSpec> joins = List.of(s.join());
        List<FieldSpec> fields = new ArrayList<>(r.draft().fields());
        fields.addAll(s.fields());
        List<DatasetSpec.DimensionSpec> dims = new ArrayList<>(r.draft().dimensions());
        dims.addAll(s.dimensions());
        DatasetSpec draft = r.draft().withModel(joins, fields, dims);
        draft =
                new DatasetSpec(
                        draft.key(),
                        draft.name(),
                        draft.description(),
                        draft.domain(),
                        draft.dataSource(),
                        "省份 × 渠道 × 日",
                        "T+1 06:00",
                        draft.base(),
                        draft.joins(),
                        draft.timeField(),
                        draft.fields(),
                        draft.dimensions(),
                        List.of(sum("page_view_total", "浏览量", "page_view"), bounceRate()),
                        List.of(),
                        List.of());
        return fx.service.save(ModelingFixture.TENANT, "sam", "traffic_daily", draft, r.version());
    }

    /** 发布内容归发布租户，重启后归属不变。占用提示和删除限制都不带出其他租户的名称。 */
    @Test
    void whatATenantPublishesBelongsToIt() {
        modeled();
        fx.service.publish(
                ModelingFixture.TENANT,
                "sam",
                "traffic_daily",
                fx.store.find("traffic_daily").orElseThrow().version());
        for (int round = 0; round < 2; round++) {
            SemanticModel all = fx.semantics.current();
            assertThat(all.owner(SemanticModel.Owned.DATASET, "traffic_daily"))
                    .contains(ModelingFixture.TENANT);
            assertThat(all.owner(SemanticModel.Owned.DATASET, "ds_trade")).isEmpty();
            DatasetSpec spec = fx.store.find("traffic_daily").orElseThrow().published();
            spec.metrics()
                    .forEach(m ->
                            assertThat(all.forTenant("other").metric(m.key()))
                                    .as(m.key())
                                    .isEmpty());
            spec.metrics()
                    .forEach(m ->
                            assertThat(all.forTenant(ModelingFixture.TENANT).metric(m.key()))
                                    .isPresent());
            spec.dimensions()
                    .forEach(d -> assertThat(all.forTenant("other").dimension(d.key())).isEmpty());
            fx.restart();
            fx.service.loadPublished();
        }
        assertThat(fx.service.list("other")).noneMatch(d -> d.key().equals("traffic_daily"));
        assertThatThrownBy(() -> fx.service.get("other", "traffic_daily"))
                .hasMessageContaining("不存在");
        assertThatThrownBy(() -> fx.service.delete("other", "traffic_daily"))
                .hasMessageContaining("不存在");
    }

    @Test
    void createInfersRolesNamesSensitivityAndSharedDimensions() {
        DatasetSpec d = createTraffic().draft();

        assertThat(d.timeField()).isEqualTo("dt");
        assertThat(d.field("dt").orElseThrow().role()).isEqualTo(SemanticType.TIME);
        assertThat(d.field("region_code").orElseThrow().role()).isEqualTo(SemanticType.IDENTIFIER);
        FieldSpec channel = d.field("channel").orElseThrow();
        assertThat(channel.role()).isEqualTo(SemanticType.DIMENSION);
        assertThat(channel.dimension()).isEqualTo("channel");
        assertThat(d.dimensions()).isEmpty();
        FieldSpec views = d.field("page_view").orElseThrow();
        assertThat(views.role()).isEqualTo(SemanticType.MEASURE);
        assertThat(views.name()).isEqualTo("浏览量");
        FieldSpec phone = d.field("visitor_phone").orElseThrow();
        assertThat(phone.sensitivity()).isEqualTo(3);
        assertThat(phone.suspectedSensitive()).isTrue();
    }

    @Test
    void createRejectsBadInput() {
        assertThatThrownBy(() ->
                        fx.service.create(
                                ModelingFixture.TENANT,
                                "sam",
                                new CreateRequest(
                                        "Bad-Key",
                                        "x",
                                        null,
                                        "trade",
                                        "warehouse",
                                        "fct_traffic_di")))
                .isInstanceOf(BiException.class)
                .hasMessageContaining("标识");
        assertThatThrownBy(() ->
                        fx.service.create(
                                ModelingFixture.TENANT,
                                "sam",
                                new CreateRequest(
                                        "ds_trade",
                                        "x",
                                        null,
                                        "trade",
                                        "warehouse",
                                        "fct_traffic_di")))
                .hasMessageContaining("已被使用");
        assertThatThrownBy(() ->
                        fx.service.create(
                                ModelingFixture.TENANT,
                                "sam",
                                new CreateRequest(
                                        "abc", "x", null, "nope", "warehouse", "fct_traffic_di")))
                .hasMessageContaining("业务域");
        assertThatThrownBy(() ->
                        fx.service.create(
                                ModelingFixture.TENANT,
                                "sam",
                                new CreateRequest(
                                        "abc", "x", null, "trade", "warehouse", "no_such_table")))
                .hasMessageContaining("不存在");
    }

    @Test
    void suggestsLookupKeysAndBindsExistingDimensions() {
        DatasetRecord r = createTraffic();
        JoinSuggestion s =
                fx.service.suggestJoin(
                        ModelingFixture.TENANT, "traffic_daily", r.draft(), "dim_region");

        assertThat(s.join().alias()).isEqualTo("r");
        assertThat(s.join().type()).isEqualTo(JoinType.LEFT);
        assertThat(s.join().keys())
                .containsExactly(new DatasetSpec.KeyPair("region_code", "region_code"));
        FieldSpec area =
                s.fields().stream()
                        .filter(f -> f.column().equals("area"))
                        .findFirst()
                        .orElseThrow();
        assertThat(area.dimension()).isEqualTo("area");
        assertThat(area.name()).as("bare column takes the shared dimension's name").isEqualTo("大区");
        FieldSpec key =
                s.fields().stream()
                        .filter(f -> f.column().equals("region_code"))
                        .findFirst()
                        .orElseThrow();
        assertThat(key.key()).isEqualTo("r_region_code");
        assertThat(key.hidden()).isTrue();
    }

    @Test
    void joinCheckFindsDuplicateKeysAndMatchRate() {
        DatasetRecord r = createTraffic();
        JoinCheck ok =
                fx.service.checkJoin(
                        ModelingFixture.TENANT,
                        "traffic_daily",
                        r.draft(),
                        fx.service
                                .suggestJoin(
                                        ModelingFixture.TENANT,
                                        "traffic_daily",
                                        r.draft(),
                                        "dim_region")
                                .join());
        assertThat(ok.completed()).isTrue();
        assertThat(ok.lookupUnique()).isTrue();
        assertThat(ok.matchRate()).isEqualTo(1.0);

        JoinSpec dup =
                new JoinSpec(
                        "dim_channel_group",
                        "g",
                        JoinType.LEFT,
                        null,
                        List.of(new DatasetSpec.KeyPair("channel", "channel")));
        JoinCheck bad =
                fx.service.checkJoin(ModelingFixture.TENANT, "traffic_daily", r.draft(), dup);
        assertThat(bad.lookupUnique()).isFalse();
        assertThat(bad.duplicates()).containsExactly("直播");
    }

    @Test
    void publishMakesMetricsQueryableWithLeftJoinAndRowPolicy() {
        DatasetRecord saved = modeled();
        ModelingService.Validation v =
                fx.service.validate(ModelingFixture.TENANT, "traffic_daily", null);
        assertThat(v.issues()).filteredOn(Issue::blocking).isEmpty();
        assertThat(v.joinChecks().get("r").lookupUnique()).isTrue();
        assertThat(v.questions()).contains("近7天各渠道的浏览量", "上周浏览量");
        assertThat(v.changes()).first().asString().startsWith("首次发布");

        ModelingService.Published p =
                fx.service.publish(ModelingFixture.TENANT, "sam", "traffic_daily", saved.version());

        assertThat(p.record().status()).isEqualTo(DatasetRecord.Status.PUBLISHED);
        assertThat(p.record().publishedVersion()).isEqualTo(1);
        assertThat(fx.semantics.current().metric("bounce_rate")).isPresent();
        assertThat(
                        fx.semantics
                                .current()
                                .table("warehouse", "fct_traffic_di")
                                .orElseThrow()
                                .columns())
                .anyMatch(c -> c.name().equals("visitor_phone") && c.sensitivity() == 3);

        SemanticQuery byArea =
                new SemanticQuery(
                        SemanticQuery.VERSION,
                        null,
                        List.of(SemanticQuery.MetricRef.of("page_view_total")),
                        List.of(),
                        List.of(SemanticQuery.DimensionRef.of("area")),
                        null,
                        null,
                        new TimeSpec(
                                null,
                                null,
                                TimeSpec.TimeRange.relative("last_week", null),
                                List.of(),
                                null,
                                null),
                        List.of(),
                        100,
                        null);
        QueryResult all = fx.queries.execute(byArea, ModelingFixture.ADMIN);
        assertThat(all.sql()).contains("LEFT JOIN dim_region r");
        assertThat(all.rows()).hasSize(3);
        QueryResult east = fx.queries.execute(byArea, ModelingFixture.SAM);
        assertThat(east.rows()).hasSize(1);
        assertThat(east.rows().get(0)).containsValue("华东");
    }

    @Test
    void duplicateLookupKeysBlockPublishing() {
        DatasetRecord r = modeled();
        JoinSpec dup =
                new JoinSpec(
                        "dim_channel_group",
                        "g",
                        JoinType.LEFT,
                        null,
                        List.of(new DatasetSpec.KeyPair("channel", "channel")));
        List<JoinSpec> joins = new ArrayList<>(r.draft().joins());
        joins.add(dup);
        DatasetRecord saved =
                fx.service.save(
                        ModelingFixture.TENANT,
                        "sam",
                        "traffic_daily",
                        r.draft().withModel(joins, r.draft().fields(), r.draft().dimensions()),
                        r.version());

        ModelingService.Validation v =
                fx.service.validate(ModelingFixture.TENANT, "traffic_daily", null);
        assertThat(v.publishable()).isFalse();
        assertThat(v.issues())
                .anyMatch(i -> i.target().equals("join:g") && i.message().contains("不唯一"));
        assertThatThrownBy(() ->
                        fx.service.publish(
                                ModelingFixture.TENANT, "sam", "traffic_daily", saved.version()))
                .isInstanceOfSatisfying(
                        BiException.class, e -> assertThat(e.details()).containsKey("issues"));
    }

    @Test
    void trialComputesTheLastSevenDays() {
        DatasetRecord r = modeled();
        QueryResult q =
                fx.service.trial(
                        ModelingFixture.TENANT,
                        "traffic_daily",
                        r.draft(),
                        "bounce_rate",
                        ModelingFixture.ADMIN);
        assertThat(q.rows()).hasSize(7);
        assertThat(fx.semantics.current().metric("bounce_rate")).isEmpty();
    }

    @Test
    void publishedDatasetsPreviewAsTheUserSeesThem() {
        TablePreview p = fx.service.rows(ModelingFixture.TENANT, "ds_trade", ModelingFixture.SAM);
        int area = p.columns().indexOf("area");
        int phone = p.columns().indexOf("top_buyer_phone");
        assertThat(p.masked()).containsExactly("top_buyer_phone");
        assertThat(p.rows())
                .isNotEmpty()
                .allMatch(row -> "华东".equals(row.get(area)))
                .allMatch(row -> row.get(phone) == null || "******".equals(row.get(phone)));
        assertThatThrownBy(
                        () -> fx.service.rows(ModelingFixture.TENANT, "nope", ModelingFixture.SAM))
                .isInstanceOf(BiException.class);
    }

    @Test
    void previewHidesHiddenFieldsMasksSensitiveOnesAndAppliesRowPolicies() {
        DatasetRecord r = modeled();
        TablePreview p =
                fx.service.preview(
                        ModelingFixture.TENANT, "traffic_daily", r.draft(), ModelingFixture.SAM);

        assertThat(p.columns())
                .contains("page_view", "area")
                .doesNotContain("region_code", "r_region_code");
        assertThat(p.masked()).containsExactly("visitor_phone");
        int area = p.columns().indexOf("area");
        assertThat(p.rows()).isNotEmpty().allMatch(row -> "华东".equals(row.get(area)));
    }

    @Test
    void collectsDimensionValuesMostFrequentFirst() {
        DatasetRecord r = createTraffic();
        ModelingService.CollectedValues v =
                fx.service.collectValues(
                        ModelingFixture.TENANT,
                        "traffic_daily",
                        r.draft(),
                        "channel",
                        ModelingFixture.SAM);
        assertThat(v.values())
                .extracting(x -> x.value())
                .containsExactlyInAnyOrder("直播", "搜索", "推荐", "线下");
        assertThat(v.truncated()).isFalse();
    }

    @Test
    void publishedComputationIsFixedButDescriptionsCanChange() {
        DatasetRecord saved = modeled();
        DatasetRecord pub =
                fx.service
                        .publish(ModelingFixture.TENANT, "sam", "traffic_daily", saved.version())
                        .record();

        List<MetricSpec> changed = new ArrayList<>();
        changed.add(sum("page_view_total", "页面浏览量", "visitor_cnt"));
        changed.add(bounceRate());
        DatasetSpec draft = withMetrics(pub.draft(), changed);
        DatasetRecord r =
                fx.service.save(
                        ModelingFixture.TENANT, "sam", "traffic_daily", draft, pub.version());
        assertThat(r.status()).isEqualTo(DatasetRecord.Status.CHANGED);
        assertThat(fx.service.validate(ModelingFixture.TENANT, "traffic_daily", null).issues())
                .anyMatch(i ->
                        i.target().equals("metric:page_view_total")
                                && i.message().contains("口径治理"));

        changed.set(0, sum("page_view_total", "页面浏览量", "page_view"));
        r =
                fx.service.save(
                        ModelingFixture.TENANT,
                        "sam",
                        "traffic_daily",
                        withMetrics(pub.draft(), changed),
                        r.version());
        ModelingService.Published again =
                fx.service.publish(ModelingFixture.TENANT, "sam", "traffic_daily", r.version());
        assertThat(again.record().publishedVersion()).isEqualTo(2);
        assertThat(again.validation().changes()).anyMatch(c -> c.contains("页面浏览量"));
        assertThat(fx.semantics.current().metric("page_view_total").orElseThrow().name())
                .isEqualTo("页面浏览量");
        assertThat(fx.semantics.current().caliber("page_view_total@v1")).isPresent();
    }

    @Test
    void metricKeysOfOtherDatasetsCannotBeTaken() {
        DatasetRecord r = modeled();
        DatasetSpec draft = withMetrics(r.draft(), List.of(sum("gmv", "GMV", "page_view")));
        fx.service.save(ModelingFixture.TENANT, "sam", "traffic_daily", draft, r.version());
        assertThat(fx.service.validate(ModelingFixture.TENANT, "traffic_daily", null).issues())
                .anyMatch(i -> i.target().equals("metric:gmv") && i.message().contains("已存在"));
    }

    @Test
    void invalidMetricsAndFieldsAreLocated() {
        DatasetRecord r = createTraffic();
        MetricSpec broken =
                new MetricSpec(
                        "x_metric",
                        "坏指标",
                        List.of(),
                        "",
                        new AggSpec(AggFunction.SUM, "channel"),
                        null,
                        null,
                        List.of(new FilterSpec("nope", "between", List.of("1"))),
                        Additivity.ADDITIVE,
                        "",
                        "number",
                        Polarity.NEUTRAL,
                        null);
        DatasetSpec draft = withMetrics(r.draft(), List.of(broken));
        List<Issue> issues =
                fx.service.validate(ModelingFixture.TENANT, "traffic_daily", draft).issues();
        assertThat(issues)
                .filteredOn(i -> i.target().equals("metric:x_metric"))
                .extracting(Issue::message)
                .anyMatch(m -> m.contains("不是度量"))
                .anyMatch(m -> m.contains("nope"))
                .anyMatch(m -> m.contains("取值个数"));
    }

    @Test
    void theUpdateTimeMustBeWellFormed() {
        DatasetRecord r = createTraffic();
        for (String bad : List.of("T+8 06:00", "T+1 6:00", "daily", "T+1 24:00")) {
            assertThat(freshnessIssues(r.draft(), bad))
                    .singleElement()
                    .satisfies(message -> assertThat(message).contains("T+N HH:MM"));
        }
        String day = r.draft().field(r.draft().timeField()).orElseThrow().column();
        assertThat(freshnessIssues(r.draft(), "T+1 06:00 @" + day)).isEmpty();
        assertThat(freshnessIssues(r.draft(), "T+1 06:00 @nope")).containsExactly("主表没有分区列 nope");
        assertThat(freshnessIssues(r.draft(), "H+30")).singleElement().asString().contains("24 小时");
        assertThat(freshnessIssues(r.draft(), "H+2")).singleElement().asString().contains("只到日期");
    }

    private List<String> freshnessIssues(DatasetSpec d, String rule) {
        DatasetSpec draft =
                new DatasetSpec(
                        d.key(),
                        d.name(),
                        d.description(),
                        d.domain(),
                        d.dataSource(),
                        d.grain(),
                        rule,
                        d.base(),
                        d.joins(),
                        d.timeField(),
                        d.fields(),
                        d.dimensions(),
                        d.metrics(),
                        List.of(),
                        List.of());
        return fx.service.validate(ModelingFixture.TENANT, "traffic_daily", draft).issues().stream()
                .filter(i -> i.target().equals("freshness"))
                .map(Issue::message)
                .toList();
    }

    @Test
    void saveChecksVersionAndImmutableParts() {
        DatasetRecord r = createTraffic();
        fx.service.save(ModelingFixture.TENANT, "sam", "traffic_daily", r.draft(), r.version());
        assertThatThrownBy(() ->
                        fx.service.save(
                                ModelingFixture.TENANT,
                                "sam",
                                "traffic_daily",
                                r.draft(),
                                r.version()))
                .isInstanceOfSatisfying(
                        BiException.class, e -> assertThat(e.code()).isEqualTo(ErrorCode.CONFLICT));
        DatasetSpec otherBase =
                new DatasetSpec(
                        "traffic_daily",
                        "x",
                        "",
                        "trade",
                        "warehouse",
                        "",
                        "",
                        new DatasetSpec.TableRef("fct_trade_di", "f"),
                        List.of(),
                        "dt",
                        List.of(),
                        List.of(),
                        List.of(),
                        List.of(),
                        List.of());
        assertThatThrownBy(() ->
                        fx.service.save(
                                ModelingFixture.TENANT,
                                "sam",
                                "traffic_daily",
                                otherBase,
                                r.version() + 1))
                .hasMessageContaining("主表");
    }

    @Test
    void codeManagedDatasetsAreListedAndReadOnly() {
        createTraffic();
        List<ModelingService.Summary> list = fx.service.list(ModelingFixture.TENANT);
        assertThat(list)
                .extracting(ModelingService.Summary::key)
                .contains("ds_trade", "traffic_daily");
        assertThat(list)
                .filteredOn(s -> s.key().equals("ds_trade"))
                .first()
                .extracting(ModelingService.Summary::status)
                .isEqualTo("CODE");

        ModelingService.View view = fx.service.get(ModelingFixture.TENANT, "ds_trade");
        assertThat(view.readOnly()).isTrue();
        assertThat(view.draft().metric("gmv")).isPresent();
        assertThat(view.draft().joins()).hasSize(1);
        assertThat(view.rowPolicies()).containsEntry("area", "area");
        assertThatThrownBy(() ->
                        fx.service.save(ModelingFixture.TENANT, "sam", "ds_trade", view.draft(), 0))
                .isInstanceOfSatisfying(
                        BiException.class,
                        e -> assertThat(e.code()).isEqualTo(ErrorCode.PERMISSION_DENIED));
    }

    @Test
    void deleteRemovesAPublishedDatasetFromTheSemanticLayer() {
        DatasetRecord saved = modeled();
        fx.service.publish(ModelingFixture.TENANT, "sam", "traffic_daily", saved.version());
        fx.service.delete(ModelingFixture.TENANT, "traffic_daily");
        assertThat(fx.semantics.current().dataset("traffic_daily")).isEmpty();
        assertThat(fx.semantics.current().metric("page_view_total")).isEmpty();
        assertThat(fx.semantics.current().table("warehouse", "fct_traffic_di")).isEmpty();
        assertThat(fx.semantics.current().table("warehouse", "fct_trade_di")).isPresent();
        assertThat(fx.store.find("traffic_daily")).isEmpty();
    }

    @Test
    void aTenantsVerifiedQuestionBlocksDeletionWithoutShowingItsWords() {
        DatasetRecord saved = modeled();
        fx.service.publish(ModelingFixture.TENANT, "sam", "traffic_daily", saved.version());
        var entry =
                new io.staffos.semantic.model.VerifiedQuery(
                        "vq_other",
                        "别家租户的问句",
                        "hash",
                        "{}",
                        List.of("page_view_total"),
                        List.of(),
                        "eve",
                        0,
                        java.time.Instant.EPOCH,
                        io.staffos.semantic.model.Enums.VerifiedQueryStatus.ACTIVE,
                        "t2");
        fx.semantics.update(b -> b.putVerifiedQuery(entry));
        assertThatThrownBy(() -> fx.service.delete(ModelingFixture.TENANT, "traffic_daily"))
                .isInstanceOfSatisfying(
                        BiException.class,
                        e ->
                                assertThat(e.getMessage() + e.details())
                                        .contains("租户新增的已验证问句")
                                        .doesNotContain(entry.question()));
        fx.semantics.update(b ->
                b.putVerifiedQuery(
                        entry.withStatus(
                                io.staffos.semantic.model.Enums.VerifiedQueryStatus.DISABLED)));
        fx.service.delete(ModelingFixture.TENANT, "traffic_daily");
        assertThat(fx.semantics.current().metric("page_view_total")).isEmpty();
    }

    @Test
    void publishedDatasetsAreLoadedAgainAfterARestart() {
        DatasetRecord saved = modeled();
        fx.service.publish(ModelingFixture.TENANT, "sam", "traffic_daily", saved.version());

        fx.restart();
        assertThat(fx.semantics.current().dataset("traffic_daily")).isEmpty();
        fx.service.loadPublished();
        assertThat(fx.semantics.current().metric("bounce_rate")).isPresent();
        assertThat(fx.store.find("traffic_daily").orElseThrow().status())
                .isEqualTo(DatasetRecord.Status.PUBLISHED);
    }

    @Test
    void aDatasetThatNoLongerLoadsIsMarkedFailedAndOthersStillLoad() {
        DatasetRecord saved = modeled();
        DatasetRecord pub =
                fx.service
                        .publish(ModelingFixture.TENANT, "sam", "traffic_daily", saved.version())
                        .record();
        DatasetSpec spec = pub.published();
        assertThat(spec).isNotNull();
        DatasetSpec broken =
                new DatasetSpec(
                        spec.key(),
                        spec.name(),
                        "",
                        "no_such_domain",
                        spec.dataSource(),
                        "",
                        "",
                        spec.base(),
                        spec.joins(),
                        spec.timeField(),
                        spec.fields(),
                        spec.dimensions(),
                        spec.metrics(),
                        List.of(),
                        List.of());
        fx.store.records.put(
                "traffic_daily",
                new DatasetRecord(
                        pub.key(),
                        pub.tenant(),
                        broken,
                        broken,
                        1,
                        pub.publishedAt(),
                        "sam",
                        DatasetRecord.Status.PUBLISHED,
                        null,
                        "sam",
                        pub.createdAt(),
                        "sam",
                        pub.updatedAt(),
                        pub.version()));

        fx.restart();
        fx.service.loadPublished();
        DatasetRecord after = fx.store.find("traffic_daily").orElseThrow();
        assertThat(after.status()).isEqualTo(DatasetRecord.Status.FAILED);
        assertThat(after.lastError()).contains("no_such_domain");
        assertThat(fx.semantics.current().dataset("ds_trade")).isPresent();
    }

    @Test
    void dataSourceUsageCountsDrafts() {
        createTraffic();
        assertThat(fx.service.usingDataSource("warehouse"))
                .extracting(DatasetRecord::key)
                .containsExactly("traffic_daily");
    }

    private static DatasetSpec withMetrics(DatasetSpec d, List<MetricSpec> metrics) {
        return new DatasetSpec(
                d.key(),
                d.name(),
                d.description(),
                d.domain(),
                d.dataSource(),
                d.grain(),
                d.freshnessSla(),
                d.base(),
                d.joins(),
                d.timeField(),
                d.fields(),
                d.dimensions(),
                metrics,
                List.of(),
                List.of());
    }
}
