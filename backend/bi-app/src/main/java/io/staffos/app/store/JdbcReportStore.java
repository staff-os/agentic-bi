package io.staffos.app.store;

import io.staffos.scheduler.Delivery;
import io.staffos.scheduler.ReportSchedule;
import io.staffos.scheduler.ReportScheduler;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

@Component
public class JdbcReportStore implements ReportScheduler.Store {
  private final JdbcClient jdbc;
  private final JsonMapper json;

  public JdbcReportStore(JdbcClient jdbc, JsonMapper json) {
    this.jdbc = jdbc;
    this.json = json;
  }

  @Override
  public void create(ReportSchedule s) {
    jdbc.sql("INSERT INTO report_plan(id,payload,enabled,cursor_at) VALUES(?,?,?,?)")
        .params(s.id(), json.writeValueAsString(s), s.enabled(), Timestamp.from(s.createdAt()))
        .update();
  }

  @Override
  public void remove(String id) {
    jdbc.sql("DELETE FROM report_plan WHERE id=?").param(id).update();
  }

  @Override
  public void enable(String id, boolean enabled, Instant now) {
    jdbc.sql("UPDATE report_plan SET enabled=?,cursor_at=? WHERE id=? AND enabled<>?")
        .params(enabled, Timestamp.from(now), id, enabled)
        .update();
  }

  @Override
  public List<ReportSchedule> list() {
    return jdbc.sql("SELECT payload,enabled FROM report_plan")
        .query((r, i) ->
            json.readValue(r.getString(1), ReportSchedule.class).withEnabled(r.getBoolean(2)))
        .list();
  }

  @Override
  public Instant cursor(ReportSchedule s) {
    return jdbc.sql("SELECT cursor_at FROM report_plan WHERE id=?")
        .param(s.id())
        .query((r, i) -> r.getTimestamp(1).toInstant())
        .optional()
        .orElse(s.createdAt());
  }

  @Override
  public boolean claim(String id, Instant expected, Instant now) {
    return jdbc.sql(
                "UPDATE report_plan SET cursor_at=? WHERE id=? AND cursor_at=? AND enabled=TRUE")
            .params(Timestamp.from(now), id, Timestamp.from(expected))
            .update()
        == 1;
  }

  @Override
  public void withhold(String plan, Instant at, io.staffos.scheduler.ReportOutcome outcome) {
    jdbc.sql("INSERT INTO report_review(id,plan_id,created_at,payload) VALUES(?,?,?,?)")
        .params(
            io.staffos.common.Ids.newId("review"),
            plan,
            Timestamp.from(at),
            json.writeValueAsString(outcome))
        .update();
  }

  @Override
  public void log(Delivery delivery) {
    jdbc.sql("INSERT INTO report_run(plan_id,payload) VALUES(?,?)")
        .params(delivery.scheduleId(), json.writeValueAsString(delivery))
        .update();
  }

  @Override
  public List<Delivery> history(String id) {
    return jdbc.sql("SELECT payload FROM report_run WHERE plan_id=? ORDER BY id DESC LIMIT 50")
        .param(id)
        .query((r, i) -> json.readValue(r.getString(1), Delivery.class))
        .list();
  }
}
