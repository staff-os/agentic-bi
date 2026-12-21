package io.staffos.app.store;

import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.common.Scope;
import io.staffos.scheduler.Delivery;
import io.staffos.scheduler.ReportOutcome;
import io.staffos.scheduler.ReportSchedule;
import io.staffos.scheduler.ReportScheduler;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

/** 人工复核不可跳过数字校验。批准后按原创建者的当前权限重新取数并审查。 */
@Component
public class ReportReviews {
  private final JdbcClient jdbc;
  private final JsonMapper json;
  private final ReportScheduler scheduler;
  private final Clock clock;

  public ReportReviews(JdbcClient jdbc, JsonMapper json, ReportScheduler scheduler, Clock clock) {
    this.jdbc = jdbc;
    this.json = json;
    this.scheduler = scheduler;
    this.clock = clock;
  }

  public record Item(
      String id,
      String scheduleId,
      String title,
      String owner,
      Instant createdAt,
      String state,
      List<String> issues,
      String body,
      @Nullable String reviewer,
      @Nullable Instant decisionAt,
      @Nullable String note,
      boolean canReview) {}

  public List<Item> list(Scope scope) {
    Map<String, ReportSchedule> visible =
        scheduler.schedules().stream()
            .filter(s ->
                s.owner().tenant().equals(scope.tenant())
                    && (scope.isAdmin() || s.owner().userId().equals(scope.userId())))
            .collect(Collectors.toMap(ReportSchedule::id, s -> s));
    if (visible.isEmpty()) {
      return List.of();
    }
    return jdbc.sql(
            "SELECT * FROM report_review WHERE plan_id IN (:ids) ORDER BY CASE WHEN state='PENDING' THEN 0 ELSE 1 END,created_at DESC")
        .param("ids", visible.keySet())
        .query((row, i) -> {
          var s = visible.get(row.getString("plan_id"));
          var outcome = json.readValue(row.getString("payload"), ReportOutcome.class);
          var at = row.getTimestamp("decision_at");
          return new Item(
              row.getString("id"),
              s.id(),
              s.name(),
              s.owner().userId(),
              row.getTimestamp("created_at").toInstant(),
              row.getString("state"),
              scope.isAdmin() ? outcome.issues() : List.of(),
              scope.isAdmin() ? outcome.body() : "",
              row.getString("reviewer"),
              at == null ? null : at.toInstant(),
              row.getString("note"),
              scope.isAdmin());
        })
        .list();
  }

  @Transactional
  public Map<String, String> decide(Scope scope, String id, boolean approve, String note) {
    if (!scope.isAdmin()) {
      throw new BiException(ErrorCode.PERMISSION_DENIED, "仅管理员可复核周报");
    }
    if (note == null || note.isBlank() || note.length() > 500) {
      throw new BiException(ErrorCode.INVALID_REQUEST, "请填写 1–500 字的复核意见");
    }
    String plan =
        jdbc.sql("SELECT plan_id FROM report_review WHERE id=?")
            .param(id)
            .query(String.class)
            .optional()
            .orElse("");
    if (scheduler.schedules().stream()
        .noneMatch(s -> s.id().equals(plan) && s.owner().tenant().equals(scope.tenant()))) {
      throw new BiException(ErrorCode.NOT_FOUND, "复核记录不存在");
    }
    int n =
        jdbc.sql(
                "UPDATE report_review SET state=?,reviewer=?,decision_at=?,note=? WHERE id=? AND state='PENDING'")
            .params(
                approve ? "APPROVED" : "REJECTED",
                scope.userId(),
                Timestamp.from(clock.instant()),
                note.strip(),
                id)
            .update();
    if (n != 1) {
      throw new BiException(ErrorCode.CONFLICT, "已处理该复核请求，请刷新记录");
    }
    if (!approve) {
      return Map.of("state", "REJECTED");
    }
    Delivery result = scheduler.runNow(plan);
    if (result.status() == Delivery.Status.FAILED) {
      throw new BiException(ErrorCode.INVALID_REQUEST, "重新生成失败，请检查周报配置后再试");
    }
    return Map.of("state", result.status().name());
  }
}
