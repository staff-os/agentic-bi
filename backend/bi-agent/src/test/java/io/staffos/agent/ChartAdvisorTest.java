package io.staffos.agent;

import static org.assertj.core.api.Assertions.assertThat;

import io.staffos.agent.chart.AnswerWriter;
import io.staffos.agent.chart.ChartAdvisor;
import io.staffos.common.Scope;
import io.staffos.query.demo.DemoModel;
import io.staffos.query.protocol.QueryParser;
import io.staffos.query.result.QueryResult;
import org.junit.jupiter.api.Test;

class ChartAdvisorTest {
    private static final AgentFixture F = new AgentFixture();
    private final Scope alice = DemoModel.steward("alice");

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
}
