package io.staffos.agent;

import static org.assertj.core.api.Assertions.assertThat;

import io.staffos.agent.chart.AnswerWriter;
import io.staffos.agent.chart.ChartAdvisor;
import io.staffos.agent.tool.Fmt;
import io.staffos.common.Scope;
import io.staffos.query.demo.DemoModel;
import io.staffos.query.protocol.QueryParser;
import io.staffos.query.result.QueryResult;
import org.junit.jupiter.api.Test;

class ChartAdvisorTest {
    private static final AgentFixture F = new AgentFixture();
    private final Scope alice = DemoModel.steward("alice");

    @Test
    void rankingDoesNotClaimTheLimitIsTheGroupCount() {
        var query =
                new QueryParser()
                        .parse(
                                """
                                {"version":"semq/v1","metrics":["gmv"],"dimensions":["channel"],
                                 "order_by":[{"field":"gmv","desc":true}],"limit":2}
                                """);
        var result = F.queries.execute(query, alice);
        assertThat(result.truncated()).isTrue();
        assertThat(new AnswerWriter().write(result, query, F.queries, alice, false))
                .contains("当前展示的 2 个渠道中，GMV最高")
                .doesNotContain("共 2 个");
    }

    @Test
    void smallPercentagesKeepPrecision() {
        assertThat(Fmt.number(9.0 / 80000, "percent")).isEqualTo("0.0113%");
        assertThat(Fmt.number(14.0 / 209000, "percent")).isEqualTo("0.0067%");
        assertThat(Fmt.number(-0.000197, "percent")).isEqualTo("-0.0197%");
        assertThat(Fmt.number(0.00000012, "percent")).isEqualTo("0.000012%");
        assertThat(Fmt.number(1e-10, "percent")).isEqualTo("<0.000001%");
        assertThat(Fmt.number(-1e-10, "percent")).isEqualTo(">-0.000001%");
        assertThat(Fmt.number(0, "percent")).isEqualTo("0.00%");
        assertThat(Fmt.number(0.001, "percent")).isEqualTo("0.10%");
    }

    private QueryResult run(String json) {
        return F.queries.execute(new QueryParser().parse(json), alice);
    }

    @Test
    void picksChartsFromTheResultShape() {
        ChartAdvisor advisor = new ChartAdvisor();
        QueryResult kpi =
                run(
                        "{\"version\":\"semq/v1\",\"metrics\":[\"gmv\"],\"time\":{\"range\":\"last_week\",\"compare\":\"wow\"}}");
        assertThat(advisor.advise(kpi).type()).isEqualTo("kpi");
        assertThat(new AnswerWriter().write(kpi)).contains("GMV").contains("周环比");
        QueryResult line =
                run(
                        "{\"version\":\"semq/v1\",\"metrics\":[\"pay_cvr\"],\"dimensions\":[\"area\"],"
                            + "\"time\":{\"grain\":\"week\",\"range\":{\"relative\":\"last_n_weeks\",\"n\":4}}}");
        assertThat(advisor.advise(line).type()).isEqualTo("line");
        assertThat(advisor.advise(line).series()).isEqualTo("area");
        assertThat(advisor.advise(line).percent()).isTrue();
        QueryResult table =
                run(
                        "{\"version\":\"semq/v1\",\"metrics\":[\"gmv\"],\"dimensions\":[\"area\",\"channel\"]}");
        assertThat(advisor.advise(table).type()).isEqualTo("table");
    }

    @Test
    void weeklyChannelsAreCountedIndependently() {
        var result =
                run(
                        "{\"version\":\"semq/v1\",\"metrics\":[\"gmv\"],\"dimensions\":[\"channel\"],"
                            + "\"time\":{\"grain\":\"week\",\"range\":{\"relative\":\"last_n_weeks\",\"n\":8}}}");
        var answer = new AnswerWriter().write(result, F.queries, alice);
        assertThat(new AnswerWriter().write(result)).contains("当前展示", "4 个渠道", "20 条记录");
        assertThat(answer).contains("预览前 20 条");
        assertThat(answer)
                .contains("8 周", "4 个渠道", "32 条记录", "周 2026-", "渠道 ")
                .doesNotContain("32 个渠道");
    }

    private static final String NOVEMBER =
            "{\"version\":\"semq/v1\",\"metrics\":[\"gmv\"],\"time\":{\"grain\":\"day\",\"range\":\"last_month\"}%s}";

    /** 预览只有 20 行，最近一期要从完整结果里取。 */
    @Test
    void theLatestPeriodIsNotTheLastPreviewRow() {
        var query = new QueryParser().parse(NOVEMBER.formatted(""));
        var result = F.queries.execute(query, alice);
        assertThat(result.rows()).hasSizeLessThan(result.rowCount());
        assertThat(new AnswerWriter().write(result, query, F.queries, alice, false))
                .contains("共 30 个日", "最近一期（2026-11-30）");
        // 没有完整结果时不能把预览的最后一行说成最近一期。
        assertThat(new AnswerWriter().write(result))
                .contains("共 30 个日", "当前只展示到 2026-11-20")
                .doesNotContain("最近一期");
    }

    @Test
    void theHighestPeriodIsNamed() {
        var trend = F.queries.execute(new QueryParser().parse(NOVEMBER.formatted("")), alice);
        var best =
                F.queries.result(trend.resultId(), alice).rows().stream()
                        .max(
                                java.util.Comparator.comparingDouble(
                                        r -> ((Number) r.get("gmv")).doubleValue()))
                        .orElseThrow();
        var query =
                new QueryParser()
                        .parse(
                                NOVEMBER.formatted(
                                        ",\"order_by\":[{\"field\":\"gmv\",\"desc\":true}]"));
        var ranked = F.queries.execute(query, alice);
        assertThat(ranked.rowCount()).isEqualTo(30);
        assertThat(new AnswerWriter().write(ranked, query, F.queries, alice, false))
                .contains("GMV最高的是「" + best.get("period") + "」")
                .doesNotContain("最近一期", "只统计了");
        assertThat(new ChartAdvisor().advise(ranked, query).type()).isEqualTo("table");
    }

    /** 12 月只过了一半，不能不加说明就说它最低。 */
    @Test
    void anUnfinishedPeriodIsPointedOut() {
        var query =
                new QueryParser()
                        .parse(
                                "{\"version\":\"semq/v1\",\"metrics\":[\"gmv\"],\"time\":{\"grain\":\"month\","
                                    + "\"range\":{\"start\":\"2026-10-01\",\"end\":\"2026-12-10\"}},"
                                    + "\"order_by\":[{\"field\":\"gmv\",\"desc\":false}]}");
        assertThat(
                        new AnswerWriter()
                                .write(
                                        F.queries.execute(query, alice),
                                        query,
                                        F.queries,
                                        alice,
                                        false))
                .contains("GMV最低的是「2026-12", "这一期只统计了 2026-12-01 至 2026-12-10");
    }
}
