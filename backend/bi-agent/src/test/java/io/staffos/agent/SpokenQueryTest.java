package io.staffos.agent;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.staffos.agent.nlq.ParseOutcome;
import io.staffos.agent.nlq.SpokenQuery;
import io.staffos.agent.nlq.Turn;
import io.staffos.common.BiException;
import io.staffos.query.demo.DemoModel;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class SpokenQueryTest {
    private static final AgentFixture F = new AgentFixture();

    @Test
    void calendarAndOrderAreExplicit() {
        var scope = DemoModel.steward("sam");
        var m = F.semantics.current(scope);
        var d = m.dataset("ds_trade").orElseThrow();
        var weekend = SpokenQuery.read("上周末GMV合计", m, d, scope, F.queries);
        assertThat(weekend).isNotNull();
        assertThat(weekend.frame().dates().start()).isEqualTo(LocalDate.of(2026, 12, 12));
        assertThat(weekend.frame().dates().end()).isEqualTo(LocalDate.of(2026, 12, 13));
        var head = SpokenQuery.read("11月头5天各省成交额", m, d, scope, F.queries);
        assertThat(head).isNotNull();
        assertThat(head.frame().dates().end()).isEqualTo(LocalDate.of(2026, 11, 5));
        var low = SpokenQuery.read("上周哪个省的成交额最低", m, d, scope, F.queries);
        assertThat(low).isNotNull();
        assertThat(low.query().orderBy().getFirst().desc()).isFalse();
        assertThat(low.query().limit()).isOne();
    }

    @Test
    void valueListsAndGroupingRemainDistinct() {
        var scope = DemoModel.steward("sam");
        var m = F.semantics.current(scope);
        var d = m.dataset("ds_trade").orElseThrow();
        var aggregate = SpokenQuery.read("上周上海和江苏合计成交额", m, d, scope, F.queries);
        var separate = SpokenQuery.read("上周上海和江苏分别成交额", m, d, scope, F.queries);
        assertThat(aggregate.frame().filters().get("province"))
                .containsExactlyInAnyOrder("上海", "江苏");
        assertThat(aggregate.frame().dimensions()).isEmpty();
        assertThat(separate.frame().dimensions()).isEqualTo(List.of("province"));
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "上周末税后成交额",
                "今年上周末GMV",
                "上周末不算未知渠道GMV",
                "上周上海和江苏退款率",
                "2月头31天订单数",
                "上周各省未支付订单数",
                "上周GMV和未知指标",
                "上周末按小时成交额",
                "上月每单净利润",
                "目前还在租的合同有多少份"
            })
    void doNotDropUnknownOrConflictingRequirements(String question) {
        var scope = DemoModel.steward("sam");
        var m = F.semantics.current(scope);
        assertThat(
                        SpokenQuery.read(
                                question, m, m.dataset("ds_trade").orElseThrow(), scope, F.queries))
                .isNull();
    }

    @Test
    void clearanceStillApplies() {
        var scope = DemoModel.guest("guest");
        var m = F.semantics.current(scope);
        assertThat(
                        SpokenQuery.read(
                                "上周末GMV", m, m.dataset("ds_trade").orElseThrow(), scope, F.queries))
                .isNull();
    }

    @Test
    void orderWithoutTopStillOrdersInTheDatabase() {
        var scope = DemoModel.steward("sam");
        var model = F.semantics.current(scope);
        var parsed =
                SpokenQuery.read(
                        "上周各省成交额",
                        model,
                        model.dataset("ds_trade").orElseThrow(),
                        scope,
                        F.queries);
        assertThat(parsed).isNotNull();
        for (var direction : List.of("升序", "降序")) {
            var query = DatasetPicker.ordered("上周各省成交额，" + direction, parsed).query();
            assertThat(query.orderBy().getFirst().desc()).isEqualTo(direction.equals("降序"));
            assertThat(query.limit()).isNull();
        }
    }

    @Test
    void partialGeographyIsNotTheNation() {
        var east = DemoModel.analyst("east", "华东");
        var m = F.semantics.current(east);
        assertThat(
                        SpokenQuery.read(
                                "上个月全国成交额",
                                m,
                                m.dataset("ds_trade").orElseThrow(),
                                east,
                                F.queries))
                .isNull();
    }

    @Test
    void deniedPairDoesNotExposeMetadata() {
        var east = DemoModel.analyst("east", "华东");
        var m = F.semantics.current(east);
        var clarify = new ParseOutcome.Clarify("需要确认", "append", "", List.of());
        DatasetPicker.requireAccess(clarify, "本周期末库存", m, east, Turn.NEW, List.of());
        DatasetPicker.requireAccess(clarify, "今天各省的库存多少", m, east, Turn.NEW, List.of());
        assertThatThrownBy(() ->
                        DatasetPicker.requireAccess(
                                clarify, "今天每个品类的库存量是多少", m, east, Turn.NEW, List.of()))
                .isInstanceOf(BiException.class)
                .hasMessageNotContaining("库存")
                .hasMessageNotContaining("品类");
    }
}
