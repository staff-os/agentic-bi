package io.staffos.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.staffos.agent.AgentService;
import io.staffos.agent.event.SessionEvent;
import io.staffos.agent.event.SessionEventStore;
import io.staffos.agent.nlq.LlmClient;
import io.staffos.agent.nlq.LlmQuestionParser;
import io.staffos.agent.nlq.ParseOutcome;
import io.staffos.agent.nlq.RuleBasedQuestionParser;
import io.staffos.agent.nlq.TableFollowUp;
import io.staffos.common.BiException;
import io.staffos.datasource.DataSourceService;
import io.staffos.datasource.DataSourceType;
import io.staffos.modeling.DatasetSpec;
import io.staffos.modeling.DatasetSpec.AggSpec;
import io.staffos.modeling.DatasetSpec.DimensionSpec;
import io.staffos.modeling.DatasetSpec.FieldSpec;
import io.staffos.modeling.DatasetSpec.MetricSpec;
import io.staffos.modeling.DatasetSpec.ValueSpec;
import io.staffos.modeling.ModelingService;
import io.staffos.query.QueryService;
import io.staffos.query.demo.DemoModel;
import io.staffos.query.protocol.SemanticQuery;
import io.staffos.semantic.model.Enums.Additivity;
import io.staffos.semantic.model.Enums.AggFunction;
import io.staffos.semantic.model.Enums.DimensionType;
import io.staffos.semantic.model.Enums.Polarity;
import io.staffos.semantic.model.Enums.SemanticType;
import io.staffos.semantic.service.SemanticRepository;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.context.TestPropertySource;
import tools.jackson.databind.json.JsonMapper;

/** 从注册数据源到问数事件。重复金额与空值可区分明细、行数和去重计数。 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@TestPropertySource(
        properties =
                "spring.datasource.url=jdbc:h2:mem:tabular;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH")
class TabularQuestionTest extends IsolatedApiTestSupport {
    @Autowired DataSourceService sources;
    @Autowired ModelingService modeling;
    @Autowired AgentService agent;
    @Autowired SemanticRepository semantic;
    @Autowired SessionEventStore events;
    @Autowired QueryService queries;
    @Autowired JsonMapper json;
    @Autowired io.micrometer.core.instrument.MeterRegistry meters;
    private static final String KEY = "branch_sales";

    private static MetricSpec metric(String field, String name, AggFunction fn) {
        return new MetricSpec(
                field + "_" + fn.name().toLowerCase(java.util.Locale.ROOT),
                name,
                List.of(),
                "",
                new AggSpec(fn, field),
                null,
                null,
                List.of(),
                Additivity.ADDITIVE,
                "",
                "number",
                Polarity.NEUTRAL,
                null);
    }

    @BeforeAll
    void load() {
        var pool =
                new DriverManagerDataSource(
                        "jdbc:h2:mem:p5source;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
                        "sa",
                        "");
        var jdbc = new JdbcTemplate(pool);
        jdbc.execute(
                "CREATE TABLE outlets(dt date, outlet varchar(20), fees decimal(16,2), size_m"
                        + " int)");
        jdbc.execute(
                "INSERT INTO outlets VALUES"
                    + " ('2026-12-14','南街店',12,60),('2026-12-14','北街店',12,90),('2026-12-14','东街店',18,70),('2026-12-14',NULL,25,120)");
        sources.registerBuiltIn(
                new DataSourceService.BuiltIn("p5retail", "门店", "", DataSourceType.H2, pool));
        sources.sync("*", "p5retail");
        var base =
                modeling.create(
                                "t1",
                                "ada",
                                new ModelingService.CreateRequest(
                                        KEY, "门店简报", null, "trade", "p5retail", "outlets"))
                        .draft();
        List<FieldSpec> fields = new ArrayList<>();
        for (var f : base.fields()) {
            boolean outlet = f.key().equals("outlet");
            var role =
                    outlet
                            ? SemanticType.DIMENSION
                            : f.key().equals("dt") ? SemanticType.TIME : SemanticType.MEASURE;
            fields.add(
                    new FieldSpec(
                            f.key(),
                            f.alias(),
                            f.column(),
                            f.dataType(),
                            role,
                            f.name(),
                            "",
                            0,
                            false,
                            outlet ? "branch" : null,
                            false,
                            null));
        }
        var values =
                List.of("南街店", "北街店", "东街店", "青松商贸有限公司", "同兴有限公司", "同兴集团").stream()
                        .map(n -> new ValueSpec(n, List.of()))
                        .toList();
        var dim = new DimensionSpec("branch", "门店", List.of(), DimensionType.NORMAL, null, values);
        var metrics =
                List.of(
                        metric("fees", "租金（百万元）", AggFunction.SUM),
                        metric("fees", "平均租金", AggFunction.AVG),
                        metric("fees", "最高租金", AggFunction.MAX),
                        metric("fees", "最低租金", AggFunction.MIN),
                        metric("size_m", "占地面积", AggFunction.SUM),
                        metric("outlet", "门店数", AggFunction.COUNT));
        var spec =
                new DatasetSpec(
                        KEY,
                        "门店简报",
                        "",
                        "trade",
                        "p5retail",
                        "一行一个门店",
                        "",
                        base.base(),
                        List.of(),
                        "dt",
                        fields,
                        List.of(dim),
                        metrics,
                        List.of(),
                        List.of());
        var saved = modeling.save("t1", "ada", KEY, spec, 0);
        modeling.publish("t1", "ada", KEY, saved.version());
    }

    private SessionEvent ask(String question) {
        var who = DemoModel.admin("ada");
        String id = agent.createSession(who, "表格问数").id();
        agent.ask(id, question, who, new AgentService.Ask(true, null, List.of(KEY), "rules"));
        var all = events.after(id, 0);
        assertThat(all.getLast().type()).isEqualTo("turn_done");
        return all.get(all.size() - 2);
    }

    private List<Double> numbers(String question, String metric) {
        var event = ask(question);
        assertThat(event.type()).as(event.payload().toString()).isEqualTo("answer");
        var rows = json.valueToTree(event.payload().get("result")).path("rows");
        var result = new ArrayList<Double>();
        rows.forEach(r -> {
            assertThat(r.has(metric)).isTrue();
            result.add(r.get(metric).asDouble());
        });
        return result;
    }

    @Test
    void detailsKeepDuplicatesAndDoNotPoisonAggregateCache() {
        assertThat(numbers("南街店和北街店的租金分别是多少", "fees_sum")).containsExactlyInAnyOrder(12d, 12d);
        assertThat(numbers("南街店和北街店的租金合计是多少", "fees_sum")).containsExactly(24d);
        assertThat(numbers("占地面积低于100的门店租金明细", "fees_sum"))
                .containsExactlyInAnyOrder(12d, 12d, 18d);
    }

    @Test
    void countsRespectUnitsAndConnectors() {
        assertThat(numbers("有多少家门店", "outlet_count")).containsExactly(3d);
        assertThat(numbers("租金超过1500万元的门店有几家", "outlet_count")).containsExactly(1d);
        assertThat(numbers("租金超过1500万元或者占地面积低于65的门店有几家", "outlet_count")).containsExactly(2d);
        assertThat(numbers("租金超过1500万元且占地面积低于65的门店有几家", "outlet_count")).containsExactly(0d);
    }

    @Test
    void selectsTheRightFunction() {
        assertThat(numbers("南街店和东街店的租金平均值", "fees_avg")).containsExactly(15d);
        assertThat(numbers("南街店和东街店的租金最大值", "fees_max")).containsExactly(18d);
        assertThat(numbers("南街店和东街店的租金最小值", "fees_min")).containsExactly(12d);
    }

    @Test
    void rejectsIncompleteOrConflictingRequests() {
        for (String q :
                List.of(
                        "南街店和未知门店的租金分别是多少",
                        "南街店租金的平均值和总和",
                        "占地面积高于1万平方米的门店有几家",
                        "租金超过15的门店有几个不同的客户",
                        "南街店租金和占地面积最高值",
                        "南街店去年租金明细")) {
            assertThat(ask(q).type()).as(q).isNotEqualTo("answer");
        }
    }

    @Test
    void countsWhyQuestionsWereNotAnsweredWithoutKeepingThem() {
        var before = unclear("value");
        assertThat(ask("西山库区南街店的租金是多少").type()).isEqualTo("clarification");
        assertThat(unclear("value")).isEqualTo(before + 1);
        assertThat(ask("南街店的租金是多少").type()).isEqualTo("answer");
        assertThat(unclear("value")).isEqualTo(before + 1);
        assertThat(meters.find("bi.question.unclear").counters())
                .allSatisfy(c ->
                        assertThat(c.getId().getTags())
                                .singleElement()
                                .satisfies(tag -> assertThat(tag.getKey()).isEqualTo("reason")));
    }

    private double unclear(String reason) {
        var counter = meters.find("bi.question.unclear").tag("reason", reason).counter();
        return counter == null ? 0 : counter.count();
    }

    @Test
    void cannotExposeCountBackingFieldsAsDetail() {
        for (String id : List.of("outlet_count", "fees_avg", "pay_cvr", "gmv")) {
            var query =
                    new SemanticQuery(
                            "semq/v1",
                            null,
                            List.of(SemanticQuery.MetricRef.of(id)),
                            List.of(),
                            List.of(),
                            null,
                            null,
                            null,
                            List.of(),
                            null,
                            new SemanticQuery.Options("detail", null, "prefer", null));
            assertThatThrownBy(() -> queries.compile(query, DemoModel.admin("ada")))
                    .isInstanceOf(BiException.class);
        }
    }

    private ParseOutcome interpret(String q, LlmClient model) {
        var parser = new LlmQuestionParser(model, queries, new RuleBasedQuestionParser(queries));
        return parser.table(q, semantic.current(), DemoModel.admin("ada"), KEY, "test")
                .orElseThrow();
    }

    @Test
    void usesEvidenceWithoutSendingAllValues() {
        var result =
                interpret(
                        "青松商贸房租多少",
                        (system, user) -> {
                            assertThat(user)
                                    .contains("青松商贸")
                                    .doesNotContain("青松商贸有限公司", "北街店", "同兴", "p5retail", "outlets");
                            return "D2 E1";
                        });
        assertThat(result).isInstanceOf(ParseOutcome.Understood.class);
        var intent = (ParseOutcome.Understood) result;
        assertThat(intent.query().detailRows()).isTrue();
        assertThat(intent.query().filters().value()).isEqualTo("青松商贸有限公司");
        assertThat(intent.source()).isEqualTo("table-model");
    }

    @Test
    void rulesAnswerWhatOneColumnCannotWithoutTheModel() {
        LlmClient fail =
                (a, b) -> {
                    throw new AssertionError("不应请求模型");
                };
        var intent = (ParseOutcome.Understood) interpret("昨天南街店的占地面积和平均租金", fail);
        assertThat(intent.source()).isEqualTo("rule");
        assertThat(intent.query().metrics()).hasSize(2);
        assertThat(intent.query().time()).isNotNull();
    }

    @Test
    void followUpsKeepEveryConditionOrNone() {
        var scope = DemoModel.admin("ada");
        LlmClient fail =
                (a, b) -> {
                    throw new AssertionError("不应请求模型");
                };
        var plain = (ParseOutcome.Understood) interpret("南街店和北街店的租金合计是多少", fail);
        var next = TableFollowUp.of(plain, semantic.current(), scope);
        assertThat(next).isNotNull();
        assertThat(next.toQuery().filters()).isEqualTo(plain.query().filters());
        var either = (ParseOutcome.Understood) interpret("租金大于15或占地面积大于70的门店有几家", fail);
        assertThat(TableFollowUp.of(either, semantic.current(), scope)).isNull();
    }

    @Test
    void rejectsUntrustedPlans() {
        for (String bad :
                List.of(
                        "D3 E1",
                        "D2 E2",
                        "D2",
                        "D2 E1 E1",
                        "D99 E1",
                        "D2 E1; select 1",
                        "S2 E1",
                        "C1 E1",
                        "X")) {
            assertThat(interpret("青松商贸房租多少", (a, b) -> bad))
                    .as(bad)
                    .isInstanceOf(ParseOutcome.Clarify.class);
        }
        assertThat(
                        interpret(
                                "青松商贸房租多少",
                                (a, b) -> {
                                    throw new IllegalStateException("测试超时");
                                }))
                .isInstanceOf(ParseOutcome.Clarify.class);
    }

    @Test
    void conflictingShortNameAndUnclearBoundaryDoNotCallTheModel() {
        LlmClient fail =
                (a, b) -> {
                    throw new AssertionError("不应请求模型");
                };
        assertThat(interpret("同兴房租多少", fail)).isInstanceOf(ParseOutcome.Clarify.class);
        assertThat(interpret("租金在10以上的门店有几家", fail)).isInstanceOf(ParseOutcome.Clarify.class);
        assertThat(interpret("南街店和北街店的租金合计是多少", fail)).isInstanceOf(ParseOutcome.Understood.class);
    }

    @Test
    void modelCannotChangeWhichColumnTheThresholdUses() {
        var q = "占地面积高于70的门店房租平均值";
        assertThat(interpret(q, (a, b) -> "A2 F3")).isInstanceOf(ParseOutcome.Understood.class);
        assertThat(interpret(q, (a, b) -> "A2 F2")).isInstanceOf(ParseOutcome.Clarify.class);
        assertThat(interpret(q, (a, b) -> "A2")).isInstanceOf(ParseOutcome.Clarify.class);
    }

    @Test
    void unresolvedAmountsNeverBecomeDetailFilters() {
        for (String text : List.of("青松商贸房租是多少，规格是240克", "青松商贸房租15年的情况", "青松商贸2020年房租是多少")) {
            assertThat(interpret(text, (a, b) -> "D2 E1")).isInstanceOf(ParseOutcome.Clarify.class);
        }
    }

    @Test
    void newCheckValidatesBothLocalAndModelCandidates() {
        var local = (ParseOutcome.Understood) interpret("南街店租金是多少", (a, b) -> "X");
        var scope = DemoModel.admin("ada");
        var candidate = local.query();
        var model = semantic.current();
        assertThat(
                        io.staffos.agent.nlq.TableExecutionCheck.issue(
                                "南街店租金是多少", model, scope, KEY, candidate))
                .isEmpty();
        for (String text : List.of("南街店和北街店租金是多少", "南街店租金，楼层3层", "南街店租金高于3000万元")) {
            assertThat(
                            io.staffos.agent.nlq.TableExecutionCheck.issue(
                                    text, model, scope, KEY, candidate))
                    .isPresent();
        }
    }
}
