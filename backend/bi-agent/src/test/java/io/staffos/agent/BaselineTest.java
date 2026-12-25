package io.staffos.agent;

import static org.assertj.core.api.Assertions.assertThat;

import io.staffos.agent.event.EventType;
import io.staffos.agent.event.SessionEvent;
import io.staffos.common.Scope;
import io.staffos.query.demo.DemoModel;
import io.staffos.review.AnalysisReport;
import io.staffos.review.Claim;
import io.staffos.review.ReviewResult;
import java.util.List;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.jdbc.core.JdbcTemplate;

/** 对比期缺数据时必须说明缺哪段日期。演示数据从 2026-08-17 开始，到 2026-12-14 为止。 */
class BaselineTest {
    private static final AgentFixture F = new AgentFixture();
    private static final Scope ALICE = DemoModel.steward("alice");

    private static List<SessionEvent> turn(AgentFixture f, String question) {
        String sid = f.agent.createSession(ALICE, "对比期").id();
        f.agent.ask(sid, question, ALICE);
        return f.events.after(sid, 0);
    }

    private static SessionEvent last(List<SessionEvent> events, String type) {
        return events.stream().filter(e -> e.type().equals(type)).reduce((a, b) -> b).orElseThrow();
    }

    private static String answer(AgentFixture f, String question) {
        return (String) last(turn(f, question), EventType.ANSWER).payload().get("text");
    }

    /** 演示库的一份副本，删掉部分数据。 */
    private static AgentFixture without(String condition) {
        AgentFixture f = new AgentFixture();
        JdbcDataSource ds = new JdbcDataSource();
        ds.setURL("jdbc:h2:mem:agent" + System.identityHashCode(f));
        new JdbcTemplate(ds).update("DELETE FROM fct_trade_di WHERE " + condition);
        return f;
    }

    @ParameterizedTest
    @CsvSource(
            delimiter = '|',
            value = {
                "10月1日到10月7日GMV同比增长多少|GMV的对比期（2025-10-01 ~ 2025-10-07）没有数据，无法计算同比。",
                "上周各渠道GMV同比|GMV的对比期（2025-12-07 ~ 2025-12-13）没有数据，无法计算同比。",
                "上周订单数同比下降的大区|订单数的对比期（2025-12-07 ~ 2025-12-13）没有数据，无法计算同比。",
                "9月GMV环比|GMV的对比期（2026-08-01 ~ 2026-08-31）从 2026-08-17 才有数据，月环比仅供参考。",
                "近4个月GMV环比|GMV的对比期（2026-04-01 ~ 2026-07-31）没有数据，无法计算环比。",
                "上周GMV和订单数同比|GMV、订单数的对比期（2025-12-07 ~ 2025-12-13）没有数据，无法计算同比。",
            })
    void saysWhichDatesAreMissing(String question, String note) {
        assertThat(answer(F, question)).endsWith(note);
    }

    @ParameterizedTest
    @ValueSource(
            strings = {"上周GMV环比", "昨天GMV比前一天怎么样", "上个月各渠道GMV环比", "上周支付转化率环比", "上周期末库存环比", "上周GMV"})
    void saysNothingWhenTheBaselineIsComplete(String question) {
        assertThat(answer(F, question)).doesNotContain("对比期", "仅供参考", "无法计算");
    }

    /** 历史数据足够早，但对比期恰好缺了一段。 */
    @Test
    void aHoleInTheHistoryIsReported() {
        AgentFixture f = without("dt = DATE '2026-12-13'");
        assertThat(answer(f, "昨天GMV比前一天怎么样")).endsWith("GMV的对比期（2026-12-13）没有数据，无法计算日环比。");
        assertThat(answer(f, "上周GMV环比")).doesNotContain("对比期");
    }

    @Test
    void aFilteredValueWithoutABaselineIsReported() {
        AgentFixture f = without("channel = '直播' AND dt < DATE '2026-12-07'");
        assertThat(answer(f, "上周直播GMV环比"))
                .endsWith("GMV的对比期（2026-11-30 ~ 2026-12-06）没有符合条件的数据，无法计算周环比。");
        // 其他渠道仍可比较，直播那一行在表格里留空。
        assertThat(answer(f, "上周各渠道GMV环比")).doesNotContain("对比期");
        assertThat(answer(f, "上周GMV前1名的渠道环比")).contains("直播").doesNotContain("对比期");
    }

    @Test
    void attributionStopsWhenLastYearIsMissing() {
        List<SessionEvent> run = turn(F, "为什么上周GMV同比下滑了");
        assertThat(run)
                .extracting(SessionEvent::type)
                .contains(EventType.NODE_ABANDONED)
                .doesNotContain(EventType.REPORT);
        assertThat((String) last(run, EventType.ANSWER).payload().get("text"))
                .contains("对比期（2025-12-07 ~ 2025-12-13）没有数据", "无法判断变化")
                .doesNotContain("%");
    }

    /** 新接入的数据第一周就能出周报：写本期数字，不编造变化，也不会因此审查不通过。 */
    @Test
    void aWeeklyReportWithoutABaselineStatesOnlyThisPeriod() {
        AgentFixture f = without("dt < DATE '2026-12-07'");
        List<SessionEvent> run = turn(f, "上周GMV按渠道生成经营周报");
        AnalysisReport report =
                (AnalysisReport) last(run, EventType.REPORT).payload().get("report");
        assertThat(report.conclusion())
                .contains("对比期（2026-11-30 ~ 2026-12-06）没有数据", "无法判断变化")
                .doesNotContain("%", "贡献", "变化集中");
        assertThat(report.claims()).extracting(Claim::text).noneMatch(t -> t.contains("贡献"));
        assertThat(((ReviewResult) last(run, EventType.REVIEW).payload().get("review")).passed())
                .isTrue();
    }

    @ParameterizedTest
    @CsvSource({
        "昨天订单数最少的省份是什么, 订单数最低的是",
        "上周GMV最低的渠道, GMV最低的是",
        "上周GMV后3名的省份, GMV最低的是",
        "上周GMV最高的渠道, GMV最高的是",
        "上周各渠道GMV, GMV最高的是",
        "上周各渠道各大区GMV最低, GMV最低的是",
    })
    void namesTheEndThatWasAskedFor(String question, String words) {
        var payload = last(turn(F, question), EventType.ANSWER).payload();
        String text = (String) payload.get("text");
        assertThat(text).contains(words);
        if (words.contains("最低")) {
            var first =
                    ((io.staffos.query.result.QueryResult) payload.get("result")).rows().getFirst();
            assertThat(text).contains(String.valueOf(first.values().iterator().next()));
        }
    }
}
