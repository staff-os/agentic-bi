package io.staffos.app.store;

import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.common.Scope;
import io.staffos.scheduler.ReportOutcome;
import io.staffos.scheduler.ReportSchedule;
import io.staffos.scheduler.ReportScheduler;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

/** 人工复核不可跳过数字校验。批准后按原来的身份（创建者或该收件人）的当前权限重新取数并审查。 */
@Component
public class ReportReviews {
    private static final Set<String> RETRIED = Set.of("DELIVERED", "WITHHELD", "RUNNING");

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

    /**
     * 一条复核记录。
     *
     * @param recipient 按收件人权限生成时是谁的那一份，否则为空
     */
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
            boolean canReview,
            @Nullable String recipient) {}

    public List<Item> list(Scope scope) {
        Map<String, ReportSchedule> visible =
                scheduler.schedules().stream()
                        .filter(s ->
                                s.owner().tenant().equals(scope.tenant())
                                        && (scope.isAdmin()
                                                || s.owner().userId().equals(scope.userId())))
                        .collect(Collectors.toMap(ReportSchedule::id, s -> s));
        if (visible.isEmpty()) {
            return List.of();
        }
        return jdbc.sql(
                        "SELECT * FROM report_review WHERE plan_id IN (:ids) ORDER BY CASE WHEN"
                                + " state='PENDING' THEN 0 ELSE 1 END,created_at DESC")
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
                            scope.isAdmin(),
                            row.getString("recipient"));
                })
                .list();
    }

    @Transactional
    public Map<String, String> decide(Scope scope, String id, boolean approve, String note) {
        if (!scope.isAdmin()) {
            throw new BiException(ErrorCode.PERMISSION_DENIED, "仅管理员可复核报告");
        }
        if (note == null || note.isBlank() || note.length() > 500) {
            throw new BiException(ErrorCode.INVALID_REQUEST, "请填写 1–500 字的复核意见");
        }
        Withheld item =
                jdbc.sql("SELECT plan_id,created_at,recipient FROM report_review WHERE id=?")
                        .param(id)
                        .query((r, i) ->
                                new Withheld(
                                        r.getString(1),
                                        r.getTimestamp(2).toInstant(),
                                        r.getString(3)))
                        .optional()
                        .orElseThrow(ReportReviews::unknown);
        String plan = item.plan();
        if (scheduler.schedules().stream()
                .noneMatch(s -> s.id().equals(plan) && s.owner().tenant().equals(scope.tenant()))) {
            throw unknown();
        }
        int n =
                jdbc.sql(
                                "UPDATE report_review SET state=?,reviewer=?,decision_at=?,note=?"
                                        + " WHERE id=? AND state='PENDING'")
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
        String state = recompute(item);
        if (!RETRIED.contains(state)) {
            throw new BiException(ErrorCode.INVALID_REQUEST, "重新生成失败，请检查报告配置和收件人后再试");
        }
        return Map.of("state", state);
    }

    /** 只重新生成待复核的那一份，同一次运行的其他收件人不会再次收到。 */
    private String recompute(Withheld item) {
        String member = item.member();
        return member == null
                ? scheduler.runNow(item.plan()).status().name()
                : scheduler.recheck(item.plan(), item.firedAt(), member).state().name();
    }

    private record Withheld(String plan, Instant firedAt, @Nullable String member) {}

    private static BiException unknown() {
        return new BiException(ErrorCode.NOT_FOUND, "复核记录不存在");
    }
}
