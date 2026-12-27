package io.staffos.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.staffos.app.store.FileSources;
import io.staffos.common.BiException;
import io.staffos.datasource.DataSourceService;
import io.staffos.datasource.DataSourceType;
import io.staffos.modeling.AutoModeler;
import io.staffos.modeling.AutoModeler.Adoption;
import io.staffos.modeling.DatasetSpec;
import io.staffos.modeling.ModelingService;
import io.staffos.query.QueryService;
import io.staffos.query.demo.DemoModel;
import io.staffos.query.protocol.SemanticQuery;
import io.staffos.query.protocol.TimeSpec;
import io.staffos.semantic.model.Enums.AggFunction;
import io.staffos.semantic.model.Enums.SemanticType;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.TestPropertySource;
import tools.jackson.databind.json.JsonMapper;

@TestPropertySource(
        properties =
                "spring.datasource.url=jdbc:h2:mem:p2Model;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH")
class AutoModelApiTest extends IsolatedApiTestSupport {
    @Autowired ModelingService service;
    @Autowired DataSourceService sources;
    @Autowired JsonMapper mapper;
    @Autowired QueryService queries;
    @Autowired FileSources files;

    private static MockMultipartFile sheet(String csv) {
        return new MockMultipartFile(
                "file", "sample.csv", "text/csv", csv.getBytes(StandardCharsets.UTF_8));
    }

    private DatasetSpec uploaded(String key, String name, String csv) {
        String source = key + "_src";
        files.upload(sources, DemoModel.admin("ada"), source, name, sheet(csv), null);
        return service.create(
                        "t1",
                        "ada",
                        new ModelingService.CreateRequest(
                                key, name, null, "trade", source, "uploaded_data"))
                .draft();
    }

    @Test
    void blankFileToReviewedModelAndExactQuery() {
        var scope = DemoModel.admin("ada");
        var draft =
                uploaded(
                        "raw_cargo",
                        "货运清单",
                        "货运单编号,发运日期,货物重量（公斤）,运费(元),单价（元）,结算状态,手机号\n"
                                + "101,2026-03-01,8,0,5,1,13700000000\n"
                                + "102,2026-03-02,4,12,6,2,13800000000\n"
                                + "103,2026-03-02,0,,6,1,13900000000\n");
        assertThat(draft.metrics()).isEmpty();
        var auto = service.automatic(scope, draft.key(), draft, 0);
        var plan = auto.preview(scope, 0);
        assertThat(plan.relations()).isEmpty();
        assertThat(plan.grain()).isEqualTo("货运单编号");
        assertThat(plan.grainBasis()).contains("非空且唯一");
        assertThat(plan.fields().getFirst().role()).isEqualTo(SemanticType.IDENTIFIER);
        assertThat(plan.fields().getFirst().primaryPosition()).isZero();
        assertThat(plan.fields()).anyMatch(f -> f.protectedField() && f.name().equals("受保护字段"));
        assertThat(plan.metrics())
                .extracting(DatasetSpec.MetricSpec::name)
                .containsExactlyInAnyOrder("货运单数", "运费", "平均运费", "货物重量", "平均货物重量");
        assertThat(plan.metrics()).allMatch(m -> m.fileEvidence() != null);
        assertThat(plan.metrics()).anyMatch(m -> m.name().equals("运费") && m.unit().equals("元"));
        assertThat(plan.metrics()).anyMatch(m -> m.name().equals("货物重量") && m.unit().equals("公斤"));
        var selected = plan.metrics().stream().map(m -> "metric:" + m.key()).toList();
        var adopted = auto.apply(scope, new Adoption(0, draft, plan.signature(), selected));
        assertThat(adopted.fields()).isEqualTo(draft.fields());
        assertThat(adopted.dimensions()).isEqualTo(draft.dimensions());
        assertThat(service.get("t1", draft.key()).draft().metrics()).isEmpty();
        service.save("t1", "ada", draft.key(), adopted, 0);
        service.publish("t1", "ada", draft.key(), 1);
        var query =
                new SemanticQuery(
                        "semq/v1",
                        null,
                        plan.metrics().stream()
                                .map(m -> SemanticQuery.MetricRef.of(m.key()))
                                .toList(),
                        List.of(),
                        List.of(),
                        null,
                        null,
                        new TimeSpec(
                                null,
                                null,
                                TimeSpec.TimeRange.absolute(
                                        LocalDate.of(2026, 3, 1), LocalDate.of(2026, 3, 2)),
                                List.of(),
                                null,
                                null),
                        List.of(),
                        100,
                        null);
        var row = queries.execute(query, scope).rows().getFirst();
        for (var metric : plan.metrics()) {
            int expected =
                    switch (metric.name()) {
                        case "货运单数" -> 3;
                        case "平均运费" -> 6;
                        case "平均货物重量" -> 4;
                        default -> 12;
                    };
            assertThat(((Number) row.get(metric.key())).doubleValue())
                    .as(metric.name())
                    .isEqualTo((double) expected);
        }
    }

    @Test
    void technicalIdentifierDoesNotGiveAnonymousNumbersAMeaning() {
        var scope = DemoModel.admin("ada");
        var draft =
                uploaded(
                        "anon_book",
                        "活动记录",
                        "event_id,发生日,c27,k,累计奖金（元）,每人奖金（元）,发放奖金（元）\n"
                                + "A1,2026-02-01,3,16,9,3,9\nB2,2026-02-01,3,28,21,4,12\n");
        var auto = service.automatic(scope, draft.key(), draft, 0);
        var plan = auto.preview(scope, 0);
        assertThat(plan.fields().getFirst().role()).isEqualTo(SemanticType.IDENTIFIER);
        assertThat(plan.fields().getFirst().reason()).contains("不能据此推断业务对象");
        assertThat(plan.warnings()).anyMatch(w -> w.contains("c27") && w.contains("来源字典"));
        assertThat(plan.metrics())
                .extracting(DatasetSpec.MetricSpec::name)
                .containsExactlyInAnyOrder("记录数", "发放奖金", "平均发放奖金");
        var total =
                plan.metrics().stream()
                        .filter(m -> m.aggregation().function() == AggFunction.SUM)
                        .findFirst()
                        .orElseThrow();
        assertThat(total.unit()).isEqualTo("元");
        var next =
                auto.apply(
                        scope,
                        new Adoption(0, draft, plan.signature(), List.of("metric:" + total.key())));
        assertThat(next.fields()).isEqualTo(draft.fields());
        service.save("t1", "ada", draft.key(), next, 0);
        service.publish("t1", "ada", draft.key(), 1);
        assertThat(value(scope, total.key())).isEqualTo(21);
    }

    @Test
    void monetarySuffixRequiresEvidenceAndCannotTurnBalancesIntoFlows() {
        var scope = DemoModel.admin("ada");
        var draft =
                uploaded(
                        "raw_ledger",
                        "结算流水",
                        "结算单编号,结算日期,劳务佣金（元）,留存本金（元）,代扣佣金,每笔佣金（元）\n"
                                + "E1,2026-02-01,4,15,1,2\nE2,2026-02-02,5,20,1,3\n");
        var plan = service.automatic(scope, draft.key(), draft, 0).preview(scope, 0);
        assertThat(plan.metrics())
                .extracting(DatasetSpec.MetricSpec::name)
                .containsExactlyInAnyOrder("结算单数", "劳务佣金", "平均劳务佣金");
    }

    @Test
    void shortEventKeysStillRequireUniquenessAndDoNotGuessUnits() {
        var scope = DemoModel.admin("ada");
        var draft =
                uploaded(
                        "raw_events",
                        "竞赛记录",
                        "轮号,登记日,投放量,单价（元）,活动秒数\nR1,2026-02-01,15,3,50\nR2,2026-02-02,5,3,10\n");
        var auto = service.automatic(scope, draft.key(), draft, 0);
        var plan = auto.preview(scope, 0);
        assertThat(plan.fields().getFirst().role()).isEqualTo(SemanticType.IDENTIFIER);
        assertThat(plan.metrics())
                .anyMatch(m -> m.name().equals("投放量") && m.unit().isEmpty())
                .anyMatch(m -> m.name().equals("平均活动秒数") && m.unit().equals("秒"))
                .noneMatch(m -> m.name().contains("单价"));
        var duplicate =
                uploaded("raw_repeat", "重复尝试", "场号,发生日,活动秒数\nR1,2026-02-01,1\nR1,2026-02-03,3\n");
        var repeated = service.automatic(scope, duplicate.key(), duplicate, 0).preview(scope, 0);
        assertThat(repeated.fields().getFirst().role()).isEqualTo(SemanticType.DIMENSION);
        assertThat(repeated.grain()).isBlank();
        assertThat(repeated.metrics()).isEmpty();
    }

    @Test
    void workbookUnitsAndDictionaryNotesAreCheckedAgainstHeaders() {
        var scope = DemoModel.admin("ada");
        var draft =
                uploaded(
                        "raw_labels",
                        "回收作业",
                        "job_id,作业日期,材料重量_kg,场地费（人民币元）,收集瓶数,分拣时长,v2,单价_元,合格瓶数（件）,分装件数（箱）\n"
                                + "V1,2026-03-01,25,90,3,11,5,2,5,10\n"
                                + "V2,2026-03-02,45,20,8,7,3,9,4,11\n");
        var base = service.automatic(scope, draft.key(), draft, 0).preview(scope, 0);
        assertThat(base.metrics())
                .anyMatch(m -> m.name().equals("材料重量") && m.unit().equals("千克"))
                .anyMatch(m -> m.name().equals("场地费") && m.unit().equals("元"))
                .anyMatch(m -> m.name().equals("收集瓶数") && m.unit().equals("瓶"))
                .noneMatch(m -> m.name().matches(".*(?:单价|合格瓶数|分装件数|v2).*"));
        var revised = annotate(annotate(annotate(draft, 0, "计数单位：批"), 5, "单位：分钟"), 6, "劳务酬金（元）");
        var plan = service.automatic(scope, draft.key(), revised, 0).preview(scope, 0);
        assertThat(plan.metrics())
                .anyMatch(m ->
                        m.aggregation().function() == AggFunction.COUNT && m.unit().equals("批"))
                .anyMatch(m -> m.name().equals("平均分拣时长") && m.unit().equals("分钟"))
                .anyMatch(m -> m.name().equals("劳务酬金") && m.unit().equals("元"));
        var conflicting = annotate(annotate(revised, 2, "单位：克"), 6, "采购单价（元）");
        var blocked = service.automatic(scope, draft.key(), conflicting, 0).preview(scope, 0);
        assertThat(blocked.metrics()).noneMatch(m -> m.name().matches(".*(?:材料重量|单价).*"));
        assertThat(blocked.warnings()).anyMatch(w -> w.contains("材料重量"));
        assertThat(service.get("t1", draft.key()).draft().metrics()).isEmpty();
    }

    private static DatasetSpec annotate(DatasetSpec draft, int index, String note) {
        var f = draft.fields().get(index);
        return draft.withField(
                new DatasetSpec.FieldSpec(
                        f.key(),
                        f.alias(),
                        f.column(),
                        f.dataType(),
                        f.role(),
                        f.name(),
                        note,
                        f.sensitivity(),
                        f.hidden(),
                        f.dimension(),
                        f.suspectedSensitive(),
                        f.calc()));
    }

    @Test
    void personVisitsKeepTheirUnitButHeadcountsNeedConfirmation() {
        var scope = DemoModel.admin("ada");
        var draft =
                uploaded(
                        "raw_attendance",
                        "签到流水",
                        "活动单号,签到日期,签到人次,接待人次数（人次）,报名人数（人）,到场人次（人）\n"
                                + "A1,2026-02-01,4,6,5,3\nA2,2026-02-02,1,2,3,2\n");
        var advice = service.automatic(scope, draft.key(), draft, 0).preview(scope, 0);
        assertThat(advice.metrics())
                .filteredOn(m -> m.aggregation().function() == AggFunction.SUM)
                .allMatch(m -> m.unit().equals("人次"))
                .extracting(DatasetSpec.MetricSpec::name)
                .containsExactlyInAnyOrder("签到人次", "接待人次数");
        assertThat(advice.warnings())
                .anyMatch(s -> s.contains("报名人数"))
                .anyMatch(s -> s.contains("到场人次"));
    }

    @Test
    void verifiedEventsSupportDeclaredCountersWithoutChangingHumanGrain() {
        var scope = DemoModel.admin("ada");
        var draft =
                uploaded(
                        "raw_packing",
                        "包装流水",
                        "加工轮次编号,开工日期,分装捆数（捆）,累计捆数（捆）,出勤人数（人）,作业分钟数（秒）\n"
                                + "W1,2026-02-03,6,6,2,16\nW2,2026-02-04,8,14,3,21\n");
        var auto = service.automatic(scope, draft.key(), draft, 0);
        var plan = auto.preview(scope, 0);
        assertThat(plan.fields().getFirst().role()).isEqualTo(SemanticType.IDENTIFIER);
        assertThat(plan.metrics())
                .extracting(DatasetSpec.MetricSpec::name)
                .containsExactlyInAnyOrder("加工轮次数", "分装捆数", "平均分装捆数");
        assertThat(plan.metrics())
                .anyMatch(m ->
                        m.unit().equals("轮") && m.aggregation().function() == AggFunction.COUNT);
        var amount =
                plan.metrics().stream()
                        .filter(m -> m.aggregation().function() == AggFunction.SUM)
                        .findFirst()
                        .orElseThrow();
        assertThat(amount.unit()).isEqualTo("捆");
        assertThat(plan.warnings())
                .anyMatch(w -> w.contains("出勤人数"))
                .anyMatch(w -> w.contains("分钟数"));
        var chosen =
                auto.apply(
                        scope,
                        new Adoption(
                                0,
                                draft,
                                plan.signature(),
                                List.of("grain", "metric:" + amount.key())));
        assertThat(chosen.grain()).isEqualTo(plan.grain());
        var again = service.automatic(scope, draft.key(), chosen, 0).preview(scope, 0);
        assertThat(again.warnings()).anyMatch(w -> w.contains("保留已有行粒度"));
        service.save("t1", "ada", draft.key(), chosen, 0);
        service.publish("t1", "ada", draft.key(), 1);
        assertThat(value(scope, amount.key())).isEqualTo(14);
    }

    private double value(io.staffos.common.Scope scope, String key) {
        var request =
                new SemanticQuery(
                        "semq/v1",
                        null,
                        List.of(SemanticQuery.MetricRef.of(key)),
                        List.of(),
                        List.of(),
                        null,
                        null,
                        new TimeSpec(
                                null,
                                null,
                                TimeSpec.TimeRange.absolute(
                                        LocalDate.of(2026, 2, 1), LocalDate.of(2026, 2, 28)),
                                List.of(),
                                null,
                                null),
                        List.of(),
                        100,
                        null);
        return ((Number) queries.execute(request, scope).rows().getFirst().get(key)).doubleValue();
    }

    @Test
    void declaredReferenceWithRepeatingKeysOffersDistinctValuesOnly() {
        var scope = DemoModel.admin("ada");
        var draft =
                uploaded(
                        "raw_visits",
                        "巡访明细",
                        "地点编号,来访日期,来访人数（人）,费用（元）\n"
                                + "X,2026-02-03,1,4\nY,2026-02-04,1,3\nX,2026-02-05,2,2\n");
        var initial = service.automatic(scope, draft.key(), draft, 0).preview(scope, 0);
        assertThat(initial.metrics()).isEmpty();
        assertThat(initial.grain()).isEmpty();
        var original = draft.fields().getFirst();
        var declared =
                draft.withField(
                        new DatasetSpec.FieldSpec(
                                original.key(),
                                original.alias(),
                                original.column(),
                                original.dataType(),
                                SemanticType.IDENTIFIER,
                                original.name(),
                                original.description(),
                                0,
                                false,
                                original.dimension(),
                                false,
                                null));
        var auto = service.automatic(scope, draft.key(), declared, 0);
        var plan = auto.preview(scope, 0);
        var metric = plan.metrics().getFirst();
        assertThat(plan.metrics()).hasSize(1);
        assertThat(metric.aggregation().function()).isEqualTo(AggFunction.COUNT_DISTINCT);
        assertThat(metric.description()).contains("不同非空值");
        var chosen =
                auto.apply(
                        scope,
                        new Adoption(
                                0, declared, plan.signature(), List.of("metric:" + metric.key())));
        service.save("t1", "ada", draft.key(), chosen, 0);
        service.publish("t1", "ada", draft.key(), 1);
        assertThat(value(scope, metric.key())).isEqualTo(2);
    }

    @Test
    void fileUpdatedBetweenPreviewAndPublicationRequiresNewEvidence() {
        var scope = DemoModel.admin("ada");
        String headers = "工序编号,登记日期,工时（小时）\n";
        var draft = uploaded("raw_process", "生产工序", headers + "A,2026-03-01,1\nB,2026-03-02,2\n");
        var auto = service.automatic(scope, draft.key(), draft, 0);
        var plan = auto.preview(scope, 0);
        var count =
                plan.metrics().stream()
                        .filter(m -> m.aggregation().function() == AggFunction.COUNT)
                        .findFirst()
                        .orElseThrow();
        var adoption = new Adoption(0, draft, plan.signature(), List.of("metric:" + count.key()));
        var adopted = auto.apply(scope, adoption);
        var source = sources.get("t1", draft.dataSource());
        files.update(
                source,
                "ada",
                source.version(),
                FileSources.Mode.REPLACE,
                sheet(headers + "A,2026-03-01,1\nA,2026-03-02,2\n"),
                null);
        assertThatThrownBy(() -> auto.apply(scope, adoption)).isInstanceOf(BiException.class);
        var again = service.automatic(scope, draft.key(), draft, 0).preview(scope, 0);
        assertThat(again.metrics()).isEmpty();
        assertThat(again.fields().getFirst().role()).isEqualTo(SemanticType.DIMENSION);
        assertThat(again.warnings()).anyMatch(w -> w.contains("已阻止"));
        service.save("t1", "ada", draft.key(), adopted, 0);
        assertThat(service.validate("t1", draft.key(), null).publishable()).isFalse();
        assertThatThrownBy(() -> service.publish("t1", "ada", draft.key(), 1))
                .isInstanceOf(BiException.class);
    }

    @Test
    void distinctReferenceCodesAreNotRecordIdentifiers() {
        var scope = DemoModel.admin("ada");
        var draft =
                uploaded(
                        "raw_external",
                        "办理明细",
                        "区域编号,登记日期,业务金额（元）\nA,2026-03-01,15\nB,2026-03-02,19\n");
        var plan = service.automatic(scope, draft.key(), draft, 0).preview(scope, 0);
        assertThat(plan.fields().getFirst().role()).isEqualTo(SemanticType.DIMENSION);
        var ambiguous =
                uploaded(
                        "raw_both",
                        "核销明细",
                        "核销单编号,客户编号,核销日期,净额（元）\nA,X,2026-03-01,15\nB,Y,2026-03-02,19\n");
        var advice = service.automatic(scope, ambiguous.key(), ambiguous, 0).preview(scope, 0);
        assertThat(advice.fields()).noneMatch(f -> f.role() == SemanticType.IDENTIFIER);
        assertThat(advice.metrics()).isEmpty();
    }

    @Test
    void competingDatesMissingKeysAndIncompatibleUnitsCannotBeGuessed() {
        var scope = DemoModel.admin("ada");
        var draft =
                uploaded(
                        "raw_checks",
                        "检验记录",
                        "检验编号,送检日期,复查日期,耗时（分钟）,费用（千克）,比例（%）\n"
                                + "A,2026-03-01,2026-03-02,4,2,50\n"
                                + "B,2026-03-02,2026-03-03,2,1,50\n");
        assertThat(draft.timeField()).isNull();
        var advice = service.automatic(scope, draft.key(), draft, 0).preview(scope, 0);
        assertThat(advice.timeField()).isNull();
        assertThat(advice.metrics())
                .extracting(DatasetSpec.MetricSpec::name)
                .containsExactlyInAnyOrder("检验数", "耗时", "平均耗时");
        assertThat(advice.warnings())
                .anyMatch(w -> w.contains("多个日期"))
                .anyMatch(w -> w.contains("费用"));
        var missing =
                uploaded(
                        "raw_missing",
                        "登记记录",
                        "登记编号,登记日期,作业时长（分钟）\nA,2026-03-01,5\n,2026-03-01,9\n");
        assertThat(service.automatic(scope, missing.key(), missing, 0).preview(scope, 0).metrics())
                .isEmpty();
    }

    @Test
    void administrativeScopeAndEvidence() throws Exception {
        var r =
                service.create(
                        "t1",
                        "sam",
                        new ModelingService.CreateRequest(
                                "p2_check", "流量分析", null, "trade", "warehouse", "fct_traffic_di"));
        String uri = "/api/v1/datasets/p2_check/model-suggestions";
        String data = mapper.writeValueAsString(r.draft());
        String sam = token("sam");
        mvc.perform(json(post(uri + "?version=0"), token("alice"), data))
                .andExpect(status().isForbidden());
        mvc.perform(json(post(uri + "?version=1"), sam, data)).andExpect(status().isConflict());
        var raw = body(json(post(uri + "?version=0"), sam, data));
        assertThat(raw).doesNotContain("直播", "最近访客手机号");
        var plan = mapper.readValue(raw, AutoModeler.Advice.class);
        assertThat(plan.relations())
                .anyMatch(x -> x.table().equals("dim_region") && x.status().equals("READY"));
        var blocked =
                plan.relations().stream()
                        .filter(x -> x.status().equals("BLOCKED"))
                        .findFirst()
                        .orElseThrow();
        var wrong = new Adoption(0, r.draft(), plan.signature(), List.of("join:" + blocked.id()));
        mvc.perform(json(post(uri + "/apply"), sam, mapper.writeValueAsString(wrong)))
                .andExpect(status().isBadRequest());
        var forged = new Adoption(0, r.draft(), "forged", List.of("grain"));
        mvc.perform(json(post(uri + "/apply"), sam, mapper.writeValueAsString(forged)))
                .andExpect(status().isConflict());
        mvc.perform(
                        json(
                                post(uri + "/apply"),
                                sam,
                                mapper.writeValueAsString(
                                        new Adoption(
                                                0, r.draft(), plan.signature(), List.of("grain")))))
                .andExpect(status().isOk());
        assertThat(service.get("t1", "p2_check").draft()).isEqualTo(r.draft());
        assertThat(body(as(get("/api/v1/datasets/p2_check"), sam))).doesNotContain("dim_region");
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "BI_P2_PG_PORT", matches = "[0-9]{4,5}")
    void postgresPhysicalCatalogWithRealCompositeKey() {
        var port = Integer.parseInt(System.getenv("BI_P2_PG_PORT"));
        var pool =
                new DriverManagerDataSource(
                        "jdbc:postgresql://127.0.0.1:" + port + "/p2_model_eval",
                        "p2_eval",
                        System.getenv("BI_P2_PG_PASSWORD"));
        sources.registerBuiltIn(
                new DataSourceService.BuiltIn(
                        "p2pg", "业务表验收", "", DataSourceType.POSTGRESQL, pool));
        sources.sync("*", "p2pg");
        var scope = DemoModel.admin("ada");
        var r =
                service.create(
                        "t1",
                        "ada",
                        new ModelingService.CreateRequest(
                                "p2_order", "订单行", null, "trade", "p2pg", "fct_line"));
        var auto = service.automatic(scope, r.key(), r.draft(), 0);
        var plan = auto.preview(scope, 0);
        var owner =
                plan.relations().stream()
                        .filter(x -> x.table().equals("dim_shop"))
                        .findFirst()
                        .orElseThrow();
        assertThat(owner.status()).as(owner.toString()).isEqualTo("READY");
        assertThat(owner.basis()).isEqualTo("数据库外键");
        assertThat(owner.keys()).hasSize(2);
        assertThat(owner.matched()).isEqualTo(3);
        assertThat(plan.relations())
                .anyMatch(x -> x.table().equals("dim_zone") && x.reason().contains("不唯一"));
        var metric = plan.metrics().getFirst();
        var d =
                auto.apply(
                        scope,
                        new Adoption(
                                0,
                                r.draft(),
                                plan.signature(),
                                List.of("grain", "metric:" + metric.key(), "join:" + owner.id())));
        var saved = service.save("t1", "ada", r.key(), d, 0);
        service.publish("t1", "ada", r.key(), saved.version());
        var query =
                new SemanticQuery(
                        "semq/v1",
                        null,
                        List.of(SemanticQuery.MetricRef.of(metric.key())),
                        List.of(),
                        List.of(SemanticQuery.DimensionRef.of("shop_name")),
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
        var result = queries.execute(query, scope);
        assertThat(result.rows()).hasSize(2);
        assertThat(
                        result.rows().stream()
                                .mapToLong(row -> ((Number) row.get(metric.key())).longValue())
                                .sum())
                .isEqualTo(180);
    }
}
