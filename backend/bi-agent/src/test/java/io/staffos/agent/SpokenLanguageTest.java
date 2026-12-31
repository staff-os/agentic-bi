package io.staffos.agent;

import static org.assertj.core.api.Assertions.assertThat;

import io.staffos.agent.nlq.ParseOutcome;
import io.staffos.agent.nlq.SpokenQuery;
import io.staffos.agent.nlq.Turn;
import io.staffos.common.Scope;
import io.staffos.query.demo.DemoModel;
import io.staffos.semantic.model.Dataset;
import io.staffos.semantic.model.Dimension;
import io.staffos.semantic.model.Metric;
import io.staffos.semantic.model.MetricCaliber;
import io.staffos.semantic.model.SemanticModel;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** 用同一结构替换业务含义、目录规模和权限，问题中的所有实质要求都须落到查询中。 */
class SpokenLanguageTest {
    private static final AgentFixture F = new AgentFixture();
    private static final Scope USER = DemoModel.steward("sam");
    private static final SemanticModel BASE = F.semantics.current(USER);
    private static final Dataset TRADE = BASE.dataset("ds_trade").orElseThrow();

    @Test
    void unknownPlaceNamesDoNotBecomeAnUnfilteredTotal() {
        for (String place : List.of("基地", "林地", "高地")) {
            var outcome = F.rules.parse("八月" + place + "的GMV总和", BASE, USER, Turn.NEW);
            assertThat(outcome).isInstanceOf(ParseOutcome.Clarify.class);
        }
        var d = BASE.dimension("channel").orElseThrow();
        var blank =
                new Dimension(
                        d.key(),
                        d.name(),
                        d.synonyms(),
                        d.domain(),
                        d.type(),
                        d.parent(),
                        List.of());
        var model = BASE.toBuilder().dimensions(List.of(blank)).build();
        var parsed = SpokenQuery.read("三月直播的成交额总和", model, TRADE, USER, F.queries);
        assertThat(parsed).isNotNull();
        assertThat(parsed.frame().filters()).containsEntry("channel", List.of("直播"));
        assertThat(SpokenQuery.read("三月荒地的成交额总和", model, TRADE, USER, F.queries)).isNull();
    }

    @Test
    void monthBoundsAndDirections() {
        var start = SpokenQuery.read("二月份前七天按渠道汇总成交额由少到多排列", BASE, TRADE, USER, F.queries);
        assertThat(start).isNotNull();
        assertThat(start.frame().dates().start()).isEqualTo(LocalDate.of(2026, 2, 1));
        assertThat(start.frame().dates().end()).isEqualTo(LocalDate.of(2026, 2, 7));
        assertThat(start.frame().dimensions()).containsExactly("channel");
        assertThat(start.query().orderBy().getFirst().desc()).isFalse();
        assertThat(start.query().limit()).isNull();
        var end = SpokenQuery.read("上个月最后十一天各渠道GMV从大到小排序", BASE, TRADE, USER, F.queries);
        assertThat(end).isNotNull();
        assertThat(end.frame().dates().start()).isEqualTo(LocalDate.of(2026, 11, 20));
        assertThat(end.frame().dates().end()).isEqualTo(LocalDate.of(2026, 11, 30));
        assertThat(end.query().orderBy().getFirst().desc()).isTrue();
    }

    @Test
    void preserveTheGroupScopeAndVerifyAllMembers() {
        var order = SpokenQuery.read("十月不同渠道的成交额由高到低排序", BASE, TRADE, USER, F.queries);
        assertThat(order.frame().dimensions()).containsExactly("channel");
        assertThat(order.query().orderBy().getFirst().desc()).isTrue();
        var members = SpokenQuery.read("上月福建与江苏两处的GMV合计", BASE, TRADE, USER, F.queries);
        assertThat(members.frame().filters().get("province")).containsExactlyInAnyOrder("福建", "江苏");
        assertThat(SpokenQuery.read("上月福建与江苏三处的GMV合计", BASE, TRADE, USER, F.queries)).isNull();
        assertThat(SpokenQuery.read("上月福建与搜索两处的GMV合计", BASE, TRADE, USER, F.queries)).isNull();
        var remaining = SpokenQuery.read("九月剔除直播之后剩余的成交额", BASE, TRADE, USER, F.queries);
        assertThat(remaining.frame().excluded()).containsEntry("channel", List.of("直播"));
        assertThat(SpokenQuery.read("九月剔除未定义之后剩余的成交额", BASE, TRADE, USER, F.queries)).isNull();
    }

    @Test
    void expenseActionsRequireAMonetaryExpenseMetric() {
        var m = BASE.metric("gmv").orElseThrow();
        var renamed =
                new Metric(
                        m.key(),
                        "配送成本",
                        List.of(),
                        "",
                        m.domain(),
                        m.type(),
                        "元",
                        m.format(),
                        m.polarity(),
                        m.defaultCaliber(),
                        m.owner(),
                        m.dependsOn(),
                        null);
        var model = BASE.toBuilder().metrics(List.of(renamed)).build();
        var answer = SpokenQuery.read("上月总共花费了多少配送成本", model, TRADE, USER, F.queries);
        assertThat(answer).isNotNull();
        assertThat(answer.frame().metrics()).containsExactly("gmv");
        assertThat(SpokenQuery.read("上月花费了多少订单数", model, TRADE, USER, F.queries)).isNull();
        assertThat(SpokenQuery.read("上月花费了多少退款金额", model, TRADE, USER, F.queries)).isNull();
    }

    @Test
    void totalsRequireCompatibleUnitsAndValues() {
        var sum = SpokenQuery.read("昨天上海与浙江的成交额加起来多少元", BASE, TRADE, USER, F.queries);
        assertThat(sum).isNotNull();
        assertThat(sum.frame().filters().get("province")).containsExactlyInAnyOrder("浙江", "上海");
        var rest = SpokenQuery.read("上月排除江苏，剩下的省份一共多少成交额", BASE, TRADE, USER, F.queries);
        assertThat(rest).isNotNull();
        assertThat(rest.frame().excluded().get("province")).containsExactly("江苏");
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "二月前二十九天GMV",
                "上月最后零天GMV",
                "十五月GMV",
                "上月按未知分组汇总GMV",
                "上月GMV加起来多少辆",
                "上周各渠道GMV从小到大排从大到小排",
                "上周排除未知，其他省份的GMV",
                "上月上海与浙江三个省份的成交额"
            })
    void noSilentRelaxation(String question) {
        assertThat(SpokenQuery.read(question, BASE, TRADE, USER, F.queries)).isNull();
    }

    @ParameterizedTest
    @ValueSource(ints = {4, 18, 19, 50, 100, 500})
    void anUnrelatedCatalogDoesNotSuppressSpokenMeasures(int size) {
        var model = catalog(size, 1);
        var picker = new DatasetPicker(F.queries);
        var result = picker.decide("三月前六天分装多少箱", model, USER);
        assertThat(result.status()).isEqualTo(DatasetPicker.Status.PICKED);
        assertThat(result.able()).hasSize(1);
        var answer = result.able().getFirst().answer();
        assertThat(answer.query().metrics().getFirst().metric()).isEqualTo("sample_0");
        assertThat(answer.frame().dates().end()).isEqualTo(LocalDate.of(2026, 3, 6));
        assertThat(picker.decide("三月前六天分装多少份", model, USER).able()).isEmpty();
    }

    @Test
    void tiedSourcesAreNeverTruncatedToOne() {
        var picker = new DatasetPicker(F.queries);
        var tie = picker.decide("三月前六天分装多少箱", catalog(50, 8), USER);
        assertThat(tie.status()).isEqualTo(DatasetPicker.Status.SEVERAL);
        assertThat(tie.able()).hasSize(6);
        var many = picker.decide("三月前六天分装多少箱", catalog(50, 23), USER);
        assertThat(many.status()).isEqualTo(DatasetPicker.Status.INCOMPLETE);
        assertThat(many.able()).isEmpty();
    }

    @Test
    void aUnitDoesNotRemoveTheFiltersBetweenItAndTheAction() {
        var model = catalog(4, 1);
        var source = model.dataset("source_0").orElseThrow();
        var parsed = SpokenQuery.read("上个月江苏分装的直播共多少箱", model, source, USER, F.queries);
        assertThat(parsed).isNotNull();
        assertThat(parsed.frame().filters())
                .containsEntry("province", List.of("江苏"))
                .containsEntry("channel", List.of("直播"));
        assertThat(SpokenQuery.read("上个月江苏分装的未知共多少箱", model, source, USER, F.queries)).isNull();
    }

    @Test
    void shadowHasNoReplacementWhenBudgetRunsOut() {
        var choices =
                new DatasetChoices(
                        new DatasetPicker(F.queries),
                        new DatasetChoices.Control() {
                            @Override
                            public DatasetChoices.Mode mode(String tenant) {
                                return DatasetChoices.Mode.SHADOW;
                            }

                            @Override
                            public void observe(
                                    io.staffos.agent.event.SessionEvent reply,
                                    DatasetChoices.Mode mode,
                                    DatasetPicker.Decision decision,
                                    String chosen) {
                                throw new AssertionError("不应在评估候选时写入观察记录");
                            }
                        });
        var reply =
                choices.consider(
                        "session",
                        "三月前六天分装多少箱",
                        List.of(),
                        Turn.NEW,
                        new ParseOutcome.Clarify("请选择", "append", "", List.of()),
                        catalog(50, 23),
                        USER);
        assertThat(reply.decision().status()).isEqualTo(DatasetPicker.Status.INCOMPLETE);
        assertThat(reply.outcome()).isNull();
    }

    private static SemanticModel catalog(int size, int matching) {
        var b = BASE.toBuilder();
        var original = BASE.metric("order_cnt").orElseThrow();
        var cal = BASE.caliber(original.defaultCaliber()).orElseThrow();
        for (int i = 0; i < size - BASE.datasets().size(); i++) {
            String key = "sample_" + i;
            String source = "source_" + i;
            String id = key + "@v1";
            b.datasets(
                    List.of(
                            new Dataset(
                                    source,
                                    "库房" + i,
                                    TRADE.domain(),
                                    TRADE.type(),
                                    TRADE.grain(),
                                    TRADE.dataSource(),
                                    TRADE.baseTable(),
                                    TRADE.baseAlias(),
                                    TRADE.joins(),
                                    TRADE.timeField(),
                                    TRADE.freshnessSla(),
                                    TRADE.fields(),
                                    null,
                                    null,
                                    List.of())));
            b.metrics(
                    List.of(
                            new Metric(
                                    key,
                                    i < matching ? "分装箱数" : "巡航里程",
                                    List.of(),
                                    "",
                                    original.domain(),
                                    original.type(),
                                    i < matching ? "箱" : "公里",
                                    original.format(),
                                    original.polarity(),
                                    id,
                                    "owner",
                                    List.of(),
                                    null)));
            b.calibers(
                    List.of(
                            new MetricCaliber(
                                    id,
                                    key,
                                    1,
                                    source,
                                    cal.aggregation(),
                                    null,
                                    null,
                                    List.of(),
                                    cal.timeField(),
                                    cal.additivity(),
                                    "",
                                    null,
                                    null,
                                    cal.status(),
                                    cal.approver(),
                                    null,
                                    null,
                                    null,
                                    null)));
        }
        return b.build();
    }
}
