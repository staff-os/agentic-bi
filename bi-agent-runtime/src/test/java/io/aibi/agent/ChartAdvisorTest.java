package io.aibi.agent;

import static org.assertj.core.api.Assertions.assertThat;

import io.aibi.agent.chart.AnswerWriter;
import io.aibi.agent.chart.ChartAdvisor;
import io.aibi.common.Scope;
import io.aibi.query.demo.DemoModel;
import io.aibi.query.protocol.QueryParser;
import io.aibi.query.result.QueryResult;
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
            "{\"version\":\"sq/1\",\"metrics\":[\"gmv\"],\"time\":{\"range\":\"last_week\",\"compare\":\"wow\"}}");
    assertThat(advisor.advise(kpi).type()).isEqualTo("kpi");
    assertThat(new AnswerWriter().write(kpi)).contains("GMV").contains("周环比");
    QueryResult line =
        run(
            "{\"version\":\"sq/1\",\"metrics\":[\"pay_cvr\"],\"dimensions\":[\"area\"],"
                + "\"time\":{\"grain\":\"week\",\"range\":{\"relative\":\"last_n_weeks\",\"n\":4}}}");
    assertThat(advisor.advise(line).type()).isEqualTo("line");
    assertThat(advisor.advise(line).series()).isEqualTo("area");
    assertThat(advisor.advise(line).percent()).isTrue();
    QueryResult table =
        run("{\"version\":\"sq/1\",\"metrics\":[\"gmv\"],\"dimensions\":[\"area\",\"channel\"]}");
    assertThat(advisor.advise(table).type()).isEqualTo("table");
  }
}
