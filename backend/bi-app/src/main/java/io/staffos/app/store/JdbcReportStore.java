package io.staffos.app.store;

import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.scheduler.Delivery;
import io.staffos.scheduler.ReportSchedule;
import io.staffos.scheduler.ReportScheduler;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.dao.DuplicateKeyException;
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

  /**
   * 已投递周报的全文。
   *
   * @param id 周报标识，用于站内链接
   * @param plan 所属周报任务
   * @param firedAt 触发时间
   * @param outcome 通过审查的内容
   */
  public record Report(
      String id, String plan, Instant firedAt, io.staffos.scheduler.ReportOutcome outcome) {}

  /** 保存一次运行的全文并返回标识。同一次运行再次保存时拒绝，调用方据此避免重复投递。 */
  String save(String plan, Instant at, io.staffos.scheduler.ReportOutcome outcome) {
    String id = io.staffos.common.Ids.newId("rep");
    try {
      jdbc.sql("INSERT INTO report_document(id,plan_id,fired_at,payload) VALUES(?,?,?,?)")
          .params(id, plan, Timestamp.from(at), json.writeValueAsString(outcome))
          .update();
    } catch (DuplicateKeyException e) {
      throw new BiException(ErrorCode.CONFLICT, "本次运行已投递，未重复发送");
    }
    return id;
  }

  public Optional<Report> report(String id) {
    return jdbc.sql("SELECT id,plan_id,fired_at,payload FROM report_document WHERE id=?")
        .param(id)
        .query((r, i) ->
            new Report(
                r.getString(1),
                r.getString(2),
                r.getTimestamp(3).toInstant(),
                json.readValue(r.getString(4), io.staffos.scheduler.ReportOutcome.class)))
        .optional();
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
