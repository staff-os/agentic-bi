package io.staffos.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.staffos.app.intelligence.OntologyAdvice;
import io.staffos.app.intelligence.OntologyAdvice.AdoptionRequest;
import io.staffos.app.store.FileSources;
import io.staffos.common.BiException;
import io.staffos.common.Scope;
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
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.TestPropertySource;
import tools.jackson.databind.json.JsonMapper;

@TestPropertySource(
        properties =
                "spring.datasource.url=jdbc:h2:mem:p2Model;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH")
class AutoModelApiTest extends IsolatedApiTestSupport {
    @Autowired ModelingService service;
    @Autowired OntologyAdvice ontology;
    @Autowired DataSourceService sources;
    @Autowired JsonMapper mapper;
    @Autowired QueryService queries;
    @Autowired FileSources files;
    @Autowired io.staffos.semantic.service.SemanticRepository catalog;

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
    void compoundIdentitySurvivesPublicationOnlyAsACompleteAuthorizedGroup() {
        var pool =
                new DriverManagerDataSource(
                        "jdbc:h2:mem:ordered_grain;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
                        "sa",
                        "");
        var jdbc = new JdbcTemplate(pool);
        jdbc.execute(
                "CREATE TABLE meter_readings(reading_id INT, zone_id INT, read_date DATE, volume"
                        + " DECIMAL(16,2), PRIMARY KEY(zone_id,reading_id))");
        jdbc.execute("COMMENT ON COLUMN meter_readings.volume IS '供应量（升）'");
        jdbc.execute("INSERT INTO meter_readings VALUES(1,1,'2026-01-01',5),(1,2,'2026-01-01',7)");
        sources.registerBuiltIn(
                new DataSourceService.BuiltIn(
                        "ordered_grain", "抄表记录", "", DataSourceType.H2, pool));
        sources.sync("*", "ordered_grain");
        var scope = DemoModel.admin("ada");
        String key = "physical_grain";
        var initial =
                service.create(
                                "t1",
                                "ada",
                                new ModelingService.CreateRequest(
                                        key,
                                        "抄表明细",
                                        null,
                                        "trade",
                                        "ordered_grain",
                                        "meter_readings"))
                        .draft();
        var auto = service.automatic(scope, key, initial, 0);
        var plan = auto.preview(scope, 0);
        var amount =
                plan.metrics().stream().filter(m -> m.unit().equals("升")).findFirst().orElseThrow();
        var selected =
                auto.apply(
                        scope,
                        new Adoption(
                                0,
                                initial,
                                plan.signature(),
                                List.of("grain", "metric:" + amount.key())));
        assertThat(selected.grainEvidence().fields()).containsExactly("zone_id", "reading_id");
        assertThat(selected.field("reading_id").orElseThrow().hidden()).isTrue();
        var first = showKey(selected, "reading_id", 0);
        service.save("t1", "ada", key, first, 0);
        service.publish("t1", "ada", key, 1);
        assertThat(ontology.suggestions(scope, key, 0, true)).isEmpty();
        var restored = service.get("t1", key).draft();
        assertThat(restored.grainEvidence()).isEqualTo(selected.grainEvidence());
        var next = showKey(restored, "zone_id", 0);
        service.save("t1", "ada", key, next, 2);
        service.publish("t1", "ada", key, 3);
        var candidate = ontology.suggestions(scope, key, 0, true).getFirst();
        assertThat(candidate.basis()).contains("zone_id + reading_id", "完整主键", "主时间 read_date");
        var request =
                new AdoptionRequest(
                        0, candidate.candidateId(), true, null, null, null, null, null, null);
        var changed =
                new Scope(
                        "t1",
                        scope.workspace(),
                        "ada",
                        scope.roles(),
                        scope.attributes(),
                        0,
                        scope.groups());
        assertThatThrownBy(() -> ontology.adopt(changed, key, true, request))
                .isInstanceOf(BiException.class);
        var object = ontology.adopt(scope, key, true, request).draft();
        assertThat(object.definition().identityFields()).containsExactly("zone_id", "reading_id");
        var field =
                ontology.suggestions(scope, object.id(), object.rev(), false).stream()
                        .filter(c -> c.key().equals("volume"))
                        .findFirst()
                        .orElseThrow();
        assertThat(field.basis()).contains("MEASURE", "体积", "升");
        assertThat(field.unit()).isEqualTo("升");
        var invalid =
                new AdoptionRequest(
                        object.rev(),
                        field.candidateId(),
                        true,
                        null,
                        "供应量",
                        "毫升",
                        null,
                        null,
                        null);
        assertThatThrownBy(() -> ontology.adopt(scope, object.id(), false, invalid))
                .isInstanceOf(BiException.class);
        jdbc.execute("ALTER TABLE meter_readings ADD area_code VARCHAR(10)");
        sources.sync("*", "ordered_grain");
        assertThat(ontology.suggestions(scope, key, 0, true)).isEmpty();
        assertThatThrownBy(() -> ontology.adopt(scope, key, true, request))
                .isInstanceOf(BiException.class);
    }

    private static DatasetSpec showKey(DatasetSpec spec, String key, int sensitivity) {
        var f = spec.field(key).orElseThrow();
        return spec.withField(
                new DatasetSpec.FieldSpec(
                        f.key(),
                        f.alias(),
                        f.column(),
                        f.dataType(),
                        f.role(),
                        f.name(),
                        f.description(),
                        sensitivity,
                        false,
                        f.dimension(),
                        false,
                        null));
    }

    @Test
    void fileSnapshotUsesLastObservedDayAndRefusesADuplicateObjectDate() {
        var scope = DemoModel.admin("ada");
        String header = "站点编号,快照日期,期末库存量（kg）\n";
        String data = "A,2026-02-03,10\nA,2026-02-04,2\nB,2026-02-04,3\n";
        var draft = uploaded("stock_readings", "库存快照", header + data);
        var auto = service.automatic(scope, draft.key(), draft, 0);
        var plan = auto.preview(scope, 0);
        assertThat(plan.metrics()).as(plan.warnings().toString()).hasSize(1);
        var stock = plan.metrics().getFirst();
        assertThat(stock.name()).isEqualTo("期末库存量");
        assertThat(stock.unit()).isEqualTo("千克");
        assertThat(stock.additivity())
                .isEqualTo(io.staffos.semantic.model.Enums.Additivity.SEMI_ADDITIVE);
        var selected =
                auto.apply(
                        scope,
                        new Adoption(0, draft, plan.signature(), List.of("metric:" + stock.key())));
        service.save("t1", "ada", draft.key(), selected, 0);
        service.publish("t1", "ada", draft.key(), 1);
        assertThat(value(scope, stock.key())).isEqualTo(5);
        var duplicate = uploaded("duplicate_readings", "库存快照", header + data + "A,2026-02-04,1\n");
        assertThat(
                        service.automatic(scope, duplicate.key(), duplicate, 0)
                                .preview(scope, 0)
                                .metrics())
                .isEmpty();
    }

    @Test
    void fileIdentityExpiresWithTheBatch() {
        var scope = DemoModel.admin("ada");
        String header = "检验单编号,检验日期,取样重量（克）\n";
        var spec = uploaded("batch_identity", "检验明细", header + "A,2026-01-03,8\nB,2026-01-04,9\n");
        var auto = service.automatic(scope, spec.key(), spec, 0);
        var plan = auto.preview(scope, 0);
        var d = auto.apply(scope, new Adoption(0, spec, plan.signature(), List.of("grain")));
        assertThat(d.grainEvidence().batchOnly()).isTrue();
        service.save("t1", "ada", spec.key(), d, 0);
        service.publish("t1", "ada", spec.key(), 1);
        var candidate = ontology.suggestions(scope, spec.key(), 0, true).getFirst();
        assertThat(candidate.basis()).contains("仅当前文件批次", "field_1");
        var source = sources.get("t1", spec.dataSource());
        files.update(
                source,
                "ada",
                source.version(),
                FileSources.Mode.REPLACE,
                sheet(header + "A,2026-01-03,8\nA,2026-01-04,9\n"),
                null);
        assertThat(ontology.suggestions(scope, spec.key(), 0, true)).isEmpty();
        var request =
                new AdoptionRequest(
                        0, candidate.candidateId(), true, null, null, null, null, null, null);
        assertThatThrownBy(() -> ontology.adopt(scope, spec.key(), true, request))
                .isInstanceOf(BiException.class);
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
    void sourceDictionaryBindsCodeUnitsAndCountingObjectOnlyToThisBatch() {
        var scope = DemoModel.admin("ada");
        var draft =
                uploaded(
                        "paper_work",
                        "分发记录",
                        "event_id,发生日期,qx_17,j9,设备组\n"
                                + "W1,2026-02-01,4,80,X\nW2,2026-02-02,6,42,Y\n");
        var base = service.automatic(scope, draft.key(), draft, 0).preview(scope, 0);
        assertThat(base.metrics()).noneMatch(m -> m.name().contains("重量"));
        var defined = dictionary(draft, 0, "记录对象=分发任务；计数单位=次");
        defined = dictionary(defined, 2, "名称=净重量；单位=公斤；倍率=1000");
        defined = dictionary(defined, 3, "名称=结算金额；单位=元；计价基准=公斤");
        var auto = service.automatic(scope, draft.key(), defined, 0);
        var plan = auto.preview(scope, 0);
        assertThat(plan.metrics())
                .extracting(DatasetSpec.MetricSpec::name)
                .containsExactlyInAnyOrder("分发任务数", "净重量", "平均净重量");
        assertThat(plan.metrics()).anyMatch(m -> m.unit().equals("次"));
        assertThat(plan.fields().get(2).reason()).contains("字典", "1000", "克");
        assertThat(plan.warnings()).anyMatch(w -> w.contains("元/公斤"));
        var sum =
                plan.metrics().stream()
                        .filter(m -> m.name().equals("净重量"))
                        .findFirst()
                        .orElseThrow();
        var applied =
                auto.apply(
                        scope,
                        new Adoption(
                                0,
                                defined,
                                plan.signature(),
                                plan.metrics().stream().map(m -> "metric:" + m.key()).toList()));
        assertThat(service.get("t1", draft.key()).draft().metrics()).isEmpty();
        var changed = dictionary(applied, 2, "名称=净重量；单位=克；倍率=1");
        assertThat(service.validate("t1", draft.key(), changed).publishable()).isFalse();
        assertThat(service.validate("t1", draft.key(), annotate(applied, 2, "")).publishable())
                .isFalse();
        service.save("t1", "ada", draft.key(), applied, 0);
        service.publish("t1", "ada", draft.key(), 1);
        assertThat(value(scope, sum.key())).isEqualTo(10);
    }

    private DatasetSpec dictionary(DatasetSpec draft, int column, String note) {
        long version = sources.get("t1", draft.dataSource()).version();
        return annotate(
                draft,
                column,
                "字典：来源="
                        + draft.dataSource()
                        + "；版本="
                        + version
                        + "；列="
                        + draft.fields().get(column).key()
                        + "；"
                        + note);
    }

    @Test
    void conflictingHeadersDuplicateNamesAndStaleDictionaryEntriesAreNotSelectable() {
        var scope = DemoModel.admin("ada");
        var draft =
                uploaded(
                        "raw_runtime",
                        "运维工单",
                        "工单编号,完成日期,预计金额（万元）,cmd_05,cmd_06,cmd_07,cmd_08,cmd_09\n"
                                + "X1,2026-02-01,15,4,1,8,12,10\nX2,2026-02-02,18,2,5,9,11,12\n");
        var d = dictionary(draft, 2, "名称=预计金额；单位=元；倍率=1");
        d = dictionary(d, 3, "名称=工时；单位=分钟；倍率=60");
        d = dictionary(d, 4, "名称=工时；单位=小时；倍率=3600");
        d = dictionary(d, 5, "名称=处理时长；单位=秒；倍率=1000");
        d = annotate(d, 6, d.fields().get(3).description());
        d = dictionary(d, 7, "名称=结算金额；单位=元；单位=万元");
        var plan = service.automatic(scope, d.key(), d, 0).preview(scope, 0);
        assertThat(plan.metrics()).extracting(DatasetSpec.MetricSpec::name).containsExactly("工单数");
        assertThat(plan.warnings())
                .anyMatch(w -> w.contains("对应多列"))
                .anyMatch(w -> w.contains("倍率"))
                .anyMatch(w -> w.contains("列键"))
                .anyMatch(w -> w.contains("重复"));
        var other =
                annotate(
                        draft,
                        3,
                        d.fields()
                                .get(3)
                                .description()
                                .replace(draft.dataSource(), "another_source"));
        var stale =
                annotate(
                        other,
                        4,
                        d.fields().get(4).description().replaceFirst("版本=[0-9]+", "版本=0"));
        var rejected = service.automatic(scope, draft.key(), stale, 0).preview(scope, 0);
        assertThat(rejected.warnings()).filteredOn(w -> w.contains("列键")).hasSize(2);
    }

    @Test
    void snapshotDatesAndHeadcountClaimsCannotBeChangedIntoEventSums() {
        var scope = DemoModel.admin("ada");
        var draft =
                uploaded(
                        "period_balance",
                        "账户余额表",
                        "记录编号,快照日期,开户日期,持有金额（元）\n"
                                + "P1,2026-02-01,2026-01-01,90\nP2,2026-02-02,2026-01-01,95\n");
        var plan = service.automatic(scope, draft.key(), draft, 0).preview(scope, 0);
        assertThat(plan.timeField()).isNull();
        assertThat(plan.kind()).isEqualTo("快照表");
        assertThat(plan.metrics()).isEmpty();
        assertThat(plan.warnings())
                .anyMatch(w -> w.contains("多个日期"))
                .anyMatch(w -> w.contains("快照日期"));
        var events =
                uploaded(
                        "active_files",
                        "受理记录",
                        "entry_id,受理日期,净重量（升）,人数（人）,服务人次（人次）\n"
                                + "P1,2026-02-01,1,1,5\nP2,2026-02-02,2,1,7\n");
        var claimed = dictionary(events, 0, "记录对象=会员；计数单位=个");
        var results = service.automatic(scope, events.key(), claimed, 0).preview(scope, 0);
        assertThat(results.metrics())
                .extracting(DatasetSpec.MetricSpec::name)
                .containsExactlyInAnyOrder("服务人次", "平均服务人次");
        assertThat(results.warnings())
                .anyMatch(w -> w.contains("记录对象"))
                .anyMatch(w -> w.contains("净重量"))
                .anyMatch(w -> w.contains("人数"));
    }

    @Test
    void unitClaimsAreCheckedAtPreviewApplyAndPublish() {
        var scope = DemoModel.admin("ada");
        var d =
                uploaded(
                        "r6_ledger",
                        "结算流水",
                        "作业单号,作业日,入账金额（元）,支出金额_USD,核算费用（万元）\n"
                                + "A1,2026-02-01,5,1,7\nA2,2026-02-02,3,2,6\n");
        var auto = service.automatic(scope, d.key(), d, 0);
        var original = auto.preview(scope, 0);
        var amount =
                original.metrics().stream()
                        .filter(m -> m.name().equals("入账金额"))
                        .findFirst()
                        .orElseThrow();
        assertThat(original.metrics())
                .anyMatch(m -> m.name().equals("支出金额") && m.unit().equals("美元"));
        var choices = List.of("metric:" + amount.key());
        var applied = auto.apply(scope, new Adoption(0, d, original.signature(), choices));
        var conflict = annotate(annotate(annotate(d, 2, "入账金额（美元）"), 3, "币种：人民币"), 4, "单位=元");
        var changed = service.automatic(scope, d.key(), conflict, 0);
        var blocked = changed.preview(scope, 0);
        assertThat(blocked.metrics())
                .allMatch(m -> m.aggregation().function() == AggFunction.COUNT);
        assertThatThrownBy(() ->
                        changed.apply(
                                scope, new Adoption(0, conflict, original.signature(), choices)))
                .isInstanceOf(BiException.class);
        assertThatThrownBy(() ->
                        changed.apply(
                                scope, new Adoption(0, conflict, blocked.signature(), choices)))
                .isInstanceOf(BiException.class);
        var bad = annotate(applied, 2, "结算币种：EUR");
        assertThat(service.validate("t1", d.key(), bad).publishable()).isFalse();
        var saved = service.save("t1", "ada", d.key(), bad, 0);
        assertThatThrownBy(() -> service.publish("t1", "ada", d.key(), saved.version()))
                .isInstanceOf(BiException.class);
        var corrected =
                service.save("t1", "ada", d.key(), annotate(applied, 2, "币种：CNY"), saved.version());
        service.publish("t1", "ada", d.key(), corrected.version());
        assertThat(value(scope, amount.key())).isEqualTo(8);
    }

    @Test
    void unlabelledAndPerObservationValuesAreNotAssumedAdditive() {
        var scope = DemoModel.admin("ada");
        var d =
                uploaded(
                        "raw_dimensions",
                        "测量明细",
                        "记录编号,作业日期,货物净重_kg,包装外径（厘米）,z7（公斤）,箱数（瓶）,打包袋数,单位成本（元）\n"
                                + "J1,2026-02-01,8,24,6,8,2,18\nJ2,2026-02-02,11,20,5,9,7,34\n");
        var auto = service.automatic(scope, d.key(), d, 0);
        var plan = auto.preview(scope, 0);
        assertThat(plan.metrics())
                .noneMatch(m ->
                        m.name().contains("z7")
                                || m.name().contains("箱数")
                                || m.name().contains("单位成本"))
                .anyMatch(m -> m.name().equals("货物净重") && m.unit().equals("千克"))
                .anyMatch(m -> m.name().equals("打包袋数") && m.unit().equals("袋"))
                .noneMatch(m ->
                        m.aggregation().function() == AggFunction.SUM && m.name().contains("外径"))
                .anyMatch(m -> m.name().equals("平均包装外径"));
        var total =
                plan.metrics().stream()
                        .filter(m -> m.name().equals("货物净重"))
                        .findFirst()
                        .orElseThrow();
        var adopted =
                auto.apply(
                        scope,
                        new Adoption(0, d, plan.signature(), List.of("metric:" + total.key())));
        service.save("t1", "ada", d.key(), adopted, 0);
        service.publish("t1", "ada", d.key(), 1);
        assertThat(value(scope, total.key())).isEqualTo(19);
    }

    @Test
    void editingAnAverageUnitAloneDoesNotCreatePriceEvidence() {
        var scope = DemoModel.admin("ada");
        var raw = uploaded("rate_change", "交接记录", "交接单号,交接日期,领取件数（件）,代办费用（元）\nA,2026-02-01,3,10\n");
        var auto = service.automatic(scope, raw.key(), raw, 0);
        var plan = auto.preview(scope, 0);
        var amount = metric(plan, "field_3", AggFunction.SUM);
        var avg = metric(plan, "field_4", AggFunction.AVG);
        var draft =
                auto.apply(
                        scope,
                        new Adoption(
                                0,
                                raw,
                                plan.signature(),
                                List.of("metric:" + amount.key(), "metric:" + avg.key())));
        var relabelled =
                new DatasetSpec.MetricSpec(
                        avg.key(),
                        avg.name(),
                        avg.synonyms(),
                        avg.description(),
                        avg.aggregation(),
                        null,
                        null,
                        avg.filters(),
                        avg.additivity(),
                        "元/件",
                        avg.format(),
                        avg.polarity(),
                        avg.fileEvidence());
        var changed = draft.withMetrics(List.of(amount, relabelled));
        service.save("t1", "ada", raw.key(), changed, 0);
        if (service.validate("t1", raw.key(), null).publishable()) {
            service.publish("t1", "ada", raw.key(), 1);
            throw new AssertionError(
                    "金额被误用为单价，实际出数 " + priceValue(raw.key(), amount, avg, "row_cost"));
        }
        assertThatThrownBy(() -> service.publish("t1", "ada", raw.key(), 1))
                .isInstanceOf(BiException.class);
    }

    @Test
    void onlyTheSelectedQuantityCanAuthorizePricing() {
        var scope = DemoModel.admin("ada");
        var raw =
                uploaded(
                        "rate_pair",
                        "分拨记录",
                        "分拨单号,分拨日期,实发件数（件）,复核数量,操作单价（元/件）\nA,2026-02-01,3,20,4\n");
        var annotated = annotate(raw, 3, "单位：件");
        var auto = service.automatic(scope, raw.key(), annotated, 0);
        var plan = auto.preview(scope, 0);
        var actual = metric(plan, "field_3", AggFunction.SUM);
        var unconfirmed = metric(plan, "field_4", AggFunction.SUM);
        var price = metric(plan, "field_5", AggFunction.AVG);
        var chosen =
                auto.apply(
                        scope,
                        new Adoption(
                                0,
                                annotated,
                                plan.signature(),
                                List.of(
                                        "metric:" + actual.key(),
                                        "metric:" + unconfirmed.key(),
                                        "metric:" + price.key())));
        service.save("t1", "ada", raw.key(), chosen, 0);
        service.publish("t1", "ada", raw.key(), 1);
        assertThat(value(scope, unconfirmed.key())).isEqualTo(20);
        assertThat(priceValue(raw.key(), actual, price, "row_cost")).isEqualTo(12);
        var published = catalog.current(scope).dataset(raw.key()).orElseThrow();
        var restored =
                mapper.readValue(
                        mapper.writeValueAsString(published),
                        io.staffos.semantic.model.Dataset.class);
        assertThat(restored.field("field_3").orElseThrow().pricingUnits()).containsExactly("件");
        assertThat(restored.field("field_4").orElseThrow().pricingUnits()).isEmpty();
        for (String op : List.of("row_cost", "weighted_price")) {
            try {
                double result = priceValue(raw.key(), unconfirmed, price, op);
                throw new AssertionError("未经核实的数量借用了其他列证据，实际出数 " + result);
            } catch (BiException blocked) {
                assertThat(blocked.code()).isEqualTo(io.staffos.common.ErrorCode.INVALID_QUERY);
            }
        }
    }

    @Test
    void aManualRateStillWorksWithAnIndependentlyConfirmedQuantity() {
        var raw = uploaded("manual_basis", "配发记录", "配发单号,配发日期,配发件数（件）,核准单价（元）\nA,2026-02-01,2,9\n");
        var count = manualAggregate("issued_items", "配发件数", AggFunction.SUM, "field_3", "件");
        var price =
                new DatasetSpec.MetricSpec(
                        "agreed_quote",
                        "核准单价",
                        List.of(),
                        "按件计价",
                        new DatasetSpec.AggSpec(AggFunction.AVG, "field_4"),
                        null,
                        null,
                        List.of(),
                        io.staffos.semantic.model.Enums.Additivity.NON_ADDITIVE,
                        "元/件",
                        "number",
                        io.staffos.semantic.model.Enums.Polarity.NEUTRAL,
                        null);
        service.save("t1", "ada", raw.key(), raw.withMetrics(List.of(count, price)), 0);
        service.publish("t1", "ada", raw.key(), 1);
        assertThat(priceValue(raw.key(), count, price, "row_cost")).isEqualTo(18);
        assertThat(priceValue(raw.key(), count, price, "weighted_price")).isEqualTo(9);
    }

    private static DatasetSpec.MetricSpec metric(
            AutoModeler.Advice plan, String key, AggFunction fn) {
        return plan.metrics().stream()
                .filter(m ->
                        m.aggregation().field().equals(key) && m.aggregation().function() == fn)
                .findFirst()
                .orElseThrow();
    }

    private double priceValue(
            String dataset,
            DatasetSpec.MetricSpec amount,
            DatasetSpec.MetricSpec price,
            String op) {
        var request =
                new SemanticQuery(
                        "semq/v1",
                        dataset,
                        List.of(
                                new SemanticQuery.MetricRef(
                                        amount.key(),
                                        null,
                                        null,
                                        new SemanticQuery.Projection(
                                                op, price.aggregation().field(), price.key()))),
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
        var answer = queries.execute(request, DemoModel.admin("ada"));
        return ((Number) answer.rows().getFirst().get("projected_measure")).doubleValue();
    }

    @Test
    void approvedPriceUsesRawRowsAndItsDeclaredDenominator() {
        var scope = DemoModel.admin("ada");
        var draft =
                uploaded(
                        "r6_weigh",
                        "计重明细",
                        "作业单号,发生日期,实收净重（克）,材料单价（元/公斤）,定额单价（元）,分摊单价（元/件）\n"
                                + "A1,2026-02-01,500,4,7,1\n"
                                + "A2,2026-02-02,1500,8,3,9\n"
                                + "A3,2026-02-03,1000,,2,6\n");
        var auto = service.automatic(scope, draft.key(), draft, 0);
        var plan = auto.preview(scope, 0);
        assertThat(plan.metrics())
                .noneMatch(m -> m.name().contains("定额") || m.name().contains("分摊"));
        var price =
                plan.metrics().stream()
                        .filter(m -> m.name().equals("材料单价"))
                        .findFirst()
                        .orElseThrow();
        var quantity =
                plan.metrics().stream()
                        .filter(m -> m.name().equals("实收净重"))
                        .findFirst()
                        .orElseThrow();
        assertThat(price.aggregation().function()).isEqualTo(AggFunction.AVG);
        assertThat(price.unit()).isEqualTo("元/公斤");
        assertThatThrownBy(() ->
                        auto.apply(
                                scope,
                                new Adoption(
                                        0,
                                        draft,
                                        plan.signature(),
                                        List.of("metric:" + price.key()))))
                .isInstanceOf(BiException.class);
        var approved =
                auto.apply(
                        scope,
                        new Adoption(
                                0,
                                draft,
                                plan.signature(),
                                List.of("metric:" + price.key(), "metric:" + quantity.key())));
        assertThat(
                        service.validate("t1", draft.key(), approved.withMetrics(List.of(price)))
                                .publishable())
                .isFalse();
        service.save("t1", "ada", draft.key(), approved, 0);
        service.publish("t1", "ada", draft.key(), 1);
        var cost =
                new SemanticQuery.MetricRef(
                        quantity.key(),
                        null,
                        null,
                        new SemanticQuery.Projection(
                                "row_cost", price.aggregation().field(), price.key()));
        var request =
                new SemanticQuery(
                        "semq/v1",
                        draft.key(),
                        List.of(cost),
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
        var answer = queries.execute(request, scope);
        assertThat(((Number) answer.rows().getFirst().get("projected_measure")).doubleValue())
                .isEqualTo(14.0);
        assertThat(answer.columns().getFirst().unit()).isEqualTo("元");
    }

    @Test
    void anExplicitObjectIdDoesNotBecomeAnEventWhenTheBatchHappensToBeUnique() {
        var scope = DemoModel.admin("ada");
        var draft =
                uploaded(
                        "r6_visitor",
                        "接待流水",
                        "地点编号,接待日期,用时（分钟）\nU1,2026-02-03,4\nU2,2026-02-04,8\n");
        var f = draft.fields().getFirst();
        var declared =
                draft.withField(
                        new DatasetSpec.FieldSpec(
                                f.key(),
                                f.alias(),
                                f.column(),
                                f.dataType(),
                                SemanticType.IDENTIFIER,
                                f.name(),
                                f.description(),
                                f.sensitivity(),
                                false,
                                f.dimension(),
                                false,
                                null));
        var plan = service.automatic(scope, draft.key(), declared, 0).preview(scope, 0);
        assertThat(plan.grain()).isBlank();
        assertThat(plan.metrics())
                .singleElement()
                .satisfies(m ->
                        assertThat(m.aggregation().function())
                                .isEqualTo(AggFunction.COUNT_DISTINCT));
    }

    @Test
    void repeatedPriceClaimsMustAgreeOnCurrencyAndTheExactDenominator() {
        var scope = DemoModel.admin("ada");
        var draft =
                uploaded(
                        "r6_tariff",
                        "发运流水",
                        "发运单号,出库日期,发运重量（公斤）,运输单价（USD/kg）\n"
                                + "Q1,2026-02-01,5,3\nQ2,2026-02-02,7,6\n");
        var consistent = dictionary(draft, 3, "名称=运输单价；单位=美元；计价基准=千克");
        var approved = service.automatic(scope, draft.key(), consistent, 0).preview(scope, 0);
        assertThat(approved.metrics())
                .anyMatch(m -> m.name().equals("运输单价") && m.unit().equals("美元/公斤"));
        for (String conflict : List.of("名称=运输单价；单位=元；计价基准=千克", "名称=运输单价；单位=美元；计价基准=克")) {
            var changed = dictionary(draft, 3, conflict);
            var plan = service.automatic(scope, draft.key(), changed, 0).preview(scope, 0);
            assertThat(plan.metrics()).noneMatch(m -> m.name().contains("运输单价"));
            assertThat(plan.warnings()).anyMatch(w -> w.contains("计价基准"));
        }
    }

    @Test
    void onlyBoundDeclarationsCanSupplyBothSidesOfPricing() {
        var scope = DemoModel.admin("ada");
        var draft =
                uploaded(
                        "pricing_inputs",
                        "分送明细",
                        "分送单号,分送日期,q_val,装载单价（元）\n" + "K1,2026-02-03,640,3\nK2,2026-02-04,360,7\n");
        var quantity = dictionary(draft, 2, "名称=装载重量；单位=克；倍率=1");
        var rate = dictionary(draft, 3, "名称=装载单价；单位=元；计价基准=公斤");
        var both = dictionary(quantity, 3, "名称=装载单价；单位=元；计价基准=公斤");
        for (var incomplete :
                List.of(
                        draft,
                        quantity,
                        rate,
                        annotate(quantity, 3, "装载单价（元/公斤）"),
                        annotate(quantity, 3, "单位：元/公斤"),
                        annotate(rate, 2, "装载重量（克）"),
                        dictionary(quantity, 3, "名称=装载单价；单位=元；计价基准=件"))) {
            var plan = service.automatic(scope, draft.key(), incomplete, 0).preview(scope, 0);
            assertThat(plan.metrics()).noneMatch(m -> m.unit().contains("/"));
        }
        var auto = service.automatic(scope, draft.key(), both, 0);
        var plan = auto.preview(scope, 0);
        var sum =
                plan.metrics().stream()
                        .filter(m -> m.name().equals("装载重量"))
                        .findFirst()
                        .orElseThrow();
        var price =
                plan.metrics().stream()
                        .filter(m -> m.unit().equals("元/公斤"))
                        .findFirst()
                        .orElseThrow();
        var chosen =
                auto.apply(
                        scope,
                        new Adoption(
                                0,
                                both,
                                plan.signature(),
                                List.of("metric:" + sum.key(), "metric:" + price.key())));
        var missing = dictionary(chosen, 2, "名称=装载重量；单位=克；倍率=1000");
        assertThat(service.validate("t1", draft.key(), missing).publishable()).isFalse();
        service.save("t1", "ada", draft.key(), chosen, 0);
        service.publish("t1", "ada", draft.key(), 1);
        assertThat(value(scope, sum.key())).isEqualTo(1000.0);
    }

    @Test
    void quantityGuessAndUnitOnlyNotesCannotBecomePriceEvidence() {
        var scope = DemoModel.admin("ada");
        var draft =
                uploaded(
                        "pricing_pack",
                        "分装流水",
                        "分装单号,作业日期,分装数量,分装单价（元/册）\n" + "J1,2026-02-01,3,4\nJ2,2026-02-02,7,5\n");
        var noted = annotate(draft, 2, "单位：册");
        var plan = service.automatic(scope, draft.key(), noted, 0).preview(scope, 0);
        assertThat(plan.metrics())
                .anyMatch(m -> m.name().equals("分装数量") && m.unit().equals("册"))
                .noneMatch(m -> m.unit().contains("/"));
        var confirmed = dictionary(draft, 2, "名称=分装数量；单位=册");
        var approved = service.automatic(scope, draft.key(), confirmed, 0).preview(scope, 0);
        assertThat(approved.metrics()).anyMatch(m -> m.unit().equals("元/册"));
    }

    @Test
    void genericCountAliasCannotDisplaceARecordNameAcrossPublishedDatasets() {
        var scope = DemoModel.admin("ada");
        var first =
                uploaded(
                        "journal_key",
                        "收件台账",
                        "收件记录编号,收件日期,寄件数（件）\nA01,2026-02-01,1\nA02,2026-02-02,2\n");
        var auto = service.automatic(scope, first.key(), first, 0);
        var plan = auto.preview(scope, 0);
        var count =
                plan.metrics().stream()
                        .filter(m -> m.name().equals("收件记录数"))
                        .findFirst()
                        .orElseThrow();
        assertThat(count.synonyms()).doesNotContain("记录数", "记录量", "记录数量");
        var selected =
                auto.apply(
                        scope,
                        new Adoption(0, first, plan.signature(), List.of("metric:" + count.key())));
        service.save("t1", "ada", first.key(), selected, 0);
        service.publish("t1", "ada", first.key(), 1);
        var next =
                uploaded("receipt_code", "汇寄作业", "operation_id,受理日期,交接件数（件）\nT01,2026-02-04,4\n");
        var after = service.automatic(scope, next.key(), next, 0).preview(scope, 0);
        assertThat(after.metrics()).anyMatch(m -> m.name().equals("记录数"));
        assertThat(value(scope, count.key())).isEqualTo(2.0);
    }

    @Test
    void piecePriceNeedsExplicitUnitAndMatchingQuantity() {
        var scope = DemoModel.admin("ada");
        var draft =
                uploaded(
                        "r6_supply",
                        "领用记录",
                        "领用单号,领用日期,领用包数（包）,v4,核定单价（元/箱）,申请金额（元/包）\n"
                                + "B1,2026-02-01,2,7,3,1\nB2,2026-02-02,7,4,6,2\n");
        var described = dictionary(draft, 3, "名称=耗材单价；单位=元；计价基准=包");
        var auto = service.automatic(scope, draft.key(), described, 0);
        var plan = auto.preview(scope, 0);
        assertThat(plan.metrics())
                .noneMatch(m -> m.name().contains("核定单价") || m.name().contains("申请金额"));
        var price =
                plan.metrics().stream()
                        .filter(m -> m.name().equals("耗材单价"))
                        .findFirst()
                        .orElseThrow();
        assertThat(price.unit()).isEqualTo("元/包");
        var applied =
                auto.apply(
                        scope,
                        new Adoption(
                                0,
                                described,
                                plan.signature(),
                                plan.metrics().stream().map(m -> "metric:" + m.key()).toList()));
        var changed = dictionary(applied, 3, "名称=耗材单价；单位=元；计价基准=箱");
        assertThat(service.validate("t1", draft.key(), changed).publishable()).isFalse();
        service.save("t1", "ada", draft.key(), applied, 0);
        service.publish("t1", "ada", draft.key(), 1);
        assertThat(value(scope, price.key())).isEqualTo(5.5);
    }

    @Test
    void personVisitsRequireAnExplicitEventSumAndFullRecordProof() {
        var raw =
                uploaded(
                        "visit_checked",
                        "入场流水",
                        "登记单编号,入场日期,入场人数（人）\nA1,2026-02-03,2\nA2,2026-02-04,0\nA3,2026-02-04,5\n");
        var scope = DemoModel.admin("ada");
        var proposals = service.automatic(scope, raw.key(), raw, 0).preview(scope, 0);
        assertThat(proposals.metrics())
                .noneMatch(m -> m.name().contains("人数") || m.name().contains("人次"));
        var complete = eventDefinition(raw, "每行代表一次入场", "入场人次");
        assertThat(
                        service.validate("t1", raw.key(), eventDefinition(raw, "按日期", "入场人次"))
                                .publishable())
                .isFalse();
        assertThat(
                        service.validate("t1", raw.key(), eventDefinition(raw, "每行代表一次入场", "人次总额"))
                                .publishable())
                .isFalse();
        assertThat(
                        service.validate(
                                        "t1",
                                        raw.key(),
                                        complete.withMetrics(List.of(complete.metrics().getLast())))
                                .publishable())
                .isFalse();
        assertThat(service.validate("t1", raw.key(), annotate(complete, 2, "单位：元")).publishable())
                .isFalse();
        service.save("t1", "ada", raw.key(), complete, 0);
        service.publish("t1", "ada", raw.key(), 1);
        assertThat(value(scope, complete.metrics().getLast().key())).isEqualTo(7);
    }

    @Test
    void headcountStockDeduplicationOrBadRecordsCannotBeReinterpretedAsVisits() {
        int i = 0;
        for (String[] example :
                List.of(
                        new String[] {"累计接待人数", "A2,2026-02-04,3"},
                        new String[] {"独立访客人数", "A2,2026-02-04,3"},
                        new String[] {"在册人数", "A2,2026-02-04,3"},
                        new String[] {"接待人数", "A1,2026-02-04,3"},
                        new String[] {"接待人数", "A2,2026-02-04,-1"},
                        new String[] {"接待人数", "A2,2026-02-04,1.5"},
                        new String[] {"接待人数", "A2,2026-02-04,"},
                        new String[] {"接待人数", "A2,,3"})) {
            String label = example[0];
            var raw =
                    uploaded(
                            "visit_risk_" + i++,
                            "接待记录",
                            "登记单编号,登记日期," + label + "（人）\nA1,2026-02-03,5\n" + example[1] + "\n");
            var claimed = eventDefinition(raw, "每条登记对应一场活动", label.replaceFirst("人数$", "人次"));
            assertThat(service.validate("t1", raw.key(), claimed).publishable())
                    .as(raw.key())
                    .isFalse();
        }
    }

    private static DatasetSpec eventDefinition(DatasetSpec raw, String grain, String name) {
        var metrics =
                List.of(
                        manualAggregate(
                                "events_" + raw.key(), "登记单数", AggFunction.COUNT, "field_1", "单"),
                        manualAggregate(
                                "visits_" + raw.key(), name, AggFunction.SUM, "field_3", "人次"));
        return new DatasetSpec(
                raw.key(),
                raw.name(),
                raw.description(),
                raw.domain(),
                raw.dataSource(),
                grain,
                raw.freshnessSla(),
                raw.base(),
                raw.joins(),
                raw.timeField(),
                raw.fields(),
                raw.dimensions(),
                metrics,
                raw.segments(),
                List.of());
    }

    private static DatasetSpec.MetricSpec manualAggregate(
            String key, String name, AggFunction fn, String column, String unit) {
        return new DatasetSpec.MetricSpec(
                key,
                name,
                List.of(),
                "",
                new DatasetSpec.AggSpec(fn, column),
                null,
                null,
                List.of(),
                io.staffos.semantic.model.Enums.Additivity.ADDITIVE,
                unit,
                "number",
                io.staffos.semantic.model.Enums.Polarity.NEUTRAL,
                null);
    }

    @Test
    void draftRateCannotStandInForMeasuredConsumption() {
        var scope = DemoModel.admin("ada");
        var raw =
                uploaded(
                        "rate_as_weight",
                        "计时流水",
                        "计时单编号,作业日期,单次用时（秒）,计时单价（元/秒）\n"
                                + "J1,2026-02-01,4,2\nJ2,2026-02-02,6,2\n");
        var invalid =
                raw.withMetrics(
                        List.of(
                                manualAggregate(
                                        "bad_weight", "总用时", AggFunction.SUM, "field_3", "秒")));
        var auto = service.automatic(scope, raw.key(), invalid, 0);
        var plan = auto.preview(scope, 0);
        assertThat(plan.metrics()).noneMatch(m -> m.unit().contains("/"));
        assertThatThrownBy(() ->
                        auto.apply(
                                scope,
                                new Adoption(
                                        0,
                                        invalid,
                                        plan.signature(),
                                        List.of("metric:" + raw.key() + "_field_4_price"))))
                .isInstanceOf(BiException.class);
        assertThat(service.validate("t1", raw.key(), invalid).publishable()).isFalse();
    }

    @Test
    void elapsedTimeCannotReplaceAUnitRateAndTheInverseAlsoHolds() {
        var scope = DemoModel.admin("ada");
        var draft =
                uploaded(
                        "durations_test",
                        "封装流水",
                        "封装单号,封装日期,单件处理时长（秒）,封装总时长（秒）,工作节拍（秒）,单件用量（毫升）\n"
                                + "X1,2026-02-01,2,20,5,6\nX2,2026-02-02,3,42,4,7\n");
        var auto = service.automatic(scope, draft.key(), draft, 0);
        var plan = auto.preview(scope, 0);
        assertThat(plan.metrics())
                .noneMatch(m ->
                        List.of("field_3", "field_5", "field_6").contains(m.aggregation().field()));
        var total =
                plan.metrics().stream()
                        .filter(m -> m.name().equals("封装总时长"))
                        .findFirst()
                        .orElseThrow();
        assertThatThrownBy(() ->
                        auto.apply(
                                scope,
                                new Adoption(
                                        0,
                                        draft,
                                        plan.signature(),
                                        List.of("metric:" + draft.key() + "_field_3"))))
                .isInstanceOf(BiException.class);
        var forged =
                draft.withMetrics(
                        List.of(
                                manualAggregate(
                                        "invalid_duration",
                                        "处理总时长",
                                        AggFunction.SUM,
                                        "field_3",
                                        "秒")));
        assertThat(service.validate("t1", draft.key(), forged).issues())
                .anyMatch(i -> i.blocking() && i.target().equals("metric:invalid_duration"));
        service.save("t1", "ada", draft.key(), forged, 0);
        assertThatThrownBy(() -> service.publish("t1", "ada", draft.key(), 1))
                .isInstanceOf(BiException.class);
        var revised = annotate(draft, 3, "记录的是平均每件用时");
        var recheck = service.automatic(scope, draft.key(), revised, 1);
        assertThat(recheck.preview(scope, 1).metrics())
                .noneMatch(m -> m.name().equals(total.name()));
        assertThatThrownBy(() ->
                        recheck.apply(
                                scope,
                                new Adoption(
                                        1,
                                        revised,
                                        plan.signature(),
                                        List.of("metric:" + total.key()))))
                .isInstanceOf(BiException.class);
        var explicitAverage =
                new DatasetSpec.MetricSpec(
                        "agreed_average",
                        "逐行等权平均处理时长",
                        List.of(),
                        "人工确认仅统计记录均值",
                        new DatasetSpec.AggSpec(AggFunction.AVG, "field_3"),
                        null,
                        null,
                        List.of(),
                        io.staffos.semantic.model.Enums.Additivity.NON_ADDITIVE,
                        "秒",
                        "number",
                        io.staffos.semantic.model.Enums.Polarity.NEUTRAL,
                        null);
        var good = draft.withMetrics(List.of(total, explicitAverage));
        service.save("t1", "ada", draft.key(), good, 1);
        service.publish("t1", "ada", draft.key(), 2);
        assertThat(value(scope, total.key())).isEqualTo(62);
        assertThat(value(scope, explicitAverage.key())).isEqualTo(2.5);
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
        var adopted =
                service.automatic(scope, draft.key(), draft, 0)
                        .apply(scope, new Adoption(0, draft, plan.signature(), List.of("grain")));
        assertThat(adopted.grainEvidence()).isNull();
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
