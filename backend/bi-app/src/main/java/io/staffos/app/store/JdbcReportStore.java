package io.staffos.app.store;

import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.scheduler.Delivery;
import io.staffos.scheduler.RecipientRun;
import io.staffos.scheduler.ReportOutcome;
import io.staffos.scheduler.ReportSchedule;
import io.staffos.scheduler.ReportScheduler;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.jspecify.annotations.Nullable;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

@Component
public class JdbcReportStore implements ReportScheduler.Store {
    private static final int MAX_DETAIL = 500;
    private static final String REPORT =
            "SELECT id,plan_id,fired_at,payload,recipient FROM report_document WHERE ";
    private static final String PROGRESS =
            "SELECT recipient,state,detail,report_id,fired_at FROM report_recipient_run WHERE"
                    + " plan_id=? ";

    private final JdbcClient jdbc;
    private final JsonMapper json;

    public JdbcReportStore(JdbcClient jdbc, JsonMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    @Override
    public void create(ReportSchedule s) {
        jdbc.sql(
                        "INSERT INTO report_plan(id,payload,enabled,cursor_at,diagnostic_tenant)"
                                + " VALUES(?,?,?,?,?)")
                .params(
                        s.id(),
                        json.writeValueAsString(s),
                        s.enabled(),
                        Timestamp.from(s.createdAt()),
                        s.owner().tenant())
                .update();
    }

    @Override
    @Transactional
    public void update(ReportSchedule s, @Nullable Instant cursor) {
        jdbc.sql("UPDATE report_plan SET payload=? WHERE id=?")
                .params(json.writeValueAsString(s), s.id())
                .update();
        if (cursor != null) {
            jdbc.sql("UPDATE report_plan SET cursor_at=? WHERE id=?")
                    .params(Timestamp.from(cursor), s.id())
                    .update();
        }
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
                        json.readValue(r.getString(1), ReportSchedule.class)
                                .withEnabled(r.getBoolean(2)))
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
                                "UPDATE report_plan SET cursor_at=? WHERE id=? AND cursor_at=? AND"
                                        + " enabled=TRUE")
                        .params(Timestamp.from(now), id, Timestamp.from(expected))
                        .update()
                == 1;
    }

    @Override
    @Transactional
    public void withhold(String plan, Instant at, @Nullable String member, ReportOutcome outcome) {
        jdbc.sql(
                        "INSERT INTO report_review(id,plan_id,created_at,payload,recipient)"
                                + " VALUES(?,?,?,?,?)")
                .params(
                        io.staffos.common.Ids.newId("review"),
                        plan,
                        Timestamp.from(at),
                        json.writeValueAsString(outcome),
                        member)
                .update();
        if (member != null) {
            settle(
                    new ReportScheduler.Todo(plan, at, member),
                    new RecipientRun(member, RecipientRun.State.WITHHELD, "已转人工复核", null));
        }
    }

    /**
     * 已投递周报的全文。
     *
     * @param id 周报标识，用于站内链接
     * @param plan 所属周报任务
     * @param firedAt 触发时间
     * @param recipient 按谁的权限生成且只给谁看。为空时按创建者权限生成，所有收件人共用
     * @param outcome 通过审查的内容
     */
    public record Report(
            String id,
            String plan,
            Instant firedAt,
            @Nullable String recipient,
            ReportOutcome outcome) {}

    /** 保存一次运行的全文并返回标识。同一次运行对同一收件人再次保存时拒绝，调用方据此避免重复投递。 */
    String save(String plan, Instant at, @Nullable String member, ReportOutcome outcome) {
        String id = io.staffos.common.Ids.newId("rep");
        try {
            jdbc.sql(
                            "INSERT INTO report_document(id,plan_id,fired_at,payload,recipient)"
                                    + " VALUES(?,?,?,?,?)")
                    .params(
                            id,
                            plan,
                            Timestamp.from(at),
                            json.writeValueAsString(outcome),
                            member == null ? "" : member)
                    .update();
        } catch (DuplicateKeyException e) {
            throw new BiException(ErrorCode.CONFLICT, "本次运行已投递，未重复发送");
        }
        return id;
    }

    public Optional<Report> report(String id) {
        return jdbc.sql(REPORT + "id=?").param(id).query(this::toReport).optional();
    }

    /** 收件人在同一次运行中自己的那一份。 */
    public Optional<Report> ownReport(Report other, String user) {
        return jdbc.sql(REPORT + "plan_id=? AND fired_at=? AND recipient=?")
                .params(other.plan(), Timestamp.from(other.firedAt()), user)
                .query(this::toReport)
                .optional();
    }

    private Report toReport(ResultSet r, int row) throws SQLException {
        String recipient = r.getString(5);
        return new Report(
                r.getString(1),
                r.getString(2),
                r.getTimestamp(3).toInstant(),
                recipient.isEmpty() ? null : recipient,
                json.readValue(r.getString(4), ReportOutcome.class));
    }

    @Override
    @Transactional
    public boolean begin(ReportSchedule s, @Nullable Instant previous, Instant firedAt) {
        if (previous != null && !claim(s.id(), previous, firedAt)) {
            return false;
        }
        log(new Delivery(s.id(), firedAt, Delivery.Status.RUNNING, "", null));
        int position = 0;
        for (String member : s.members()) {
            jdbc.sql(
                            "INSERT INTO"
                                + " report_recipient_run(plan_id,fired_at,recipient,position,state)"
                                + " VALUES(?,?,?,?,'PENDING')")
                    .params(s.id(), Timestamp.from(firedAt), member, position++)
                    .update();
        }
        return true;
    }

    @Override
    public List<ReportScheduler.Todo> todo(Instant abandoned) {
        return jdbc.sql(
                        "SELECT plan_id,fired_at,recipient FROM report_recipient_run WHERE"
                                + " state='PENDING' OR (state='RUNNING' AND started_at<?) ORDER BY"
                                + " fired_at,plan_id,position")
                .param(Timestamp.from(abandoned))
                .query((r, i) ->
                        new ReportScheduler.Todo(
                                r.getString(1), r.getTimestamp(2).toInstant(), r.getString(3)))
                .list();
    }

    @Override
    public boolean take(ReportScheduler.Todo item, Instant now, Instant abandoned) {
        return jdbc.sql(
                                "UPDATE report_recipient_run SET state='RUNNING',started_at=? WHERE"
                                    + " plan_id=? AND fired_at=? AND recipient=? AND"
                                    + " (state='PENDING' OR (state='RUNNING' AND started_at<?))")
                        .params(
                                Timestamp.from(now),
                                item.plan(),
                                Timestamp.from(item.firedAt()),
                                item.member(),
                                Timestamp.from(abandoned))
                        .update()
                == 1;
    }

    @Override
    public boolean reopen(ReportScheduler.Todo item, Instant now) {
        return jdbc.sql(
                                "UPDATE report_recipient_run SET state='RUNNING',started_at=? WHERE"
                                        + " plan_id=? AND fired_at=? AND recipient=? AND"
                                        + " state='WITHHELD'")
                        .params(
                                Timestamp.from(now),
                                item.plan(),
                                Timestamp.from(item.firedAt()),
                                item.member())
                        .update()
                == 1;
    }

    @Override
    public void settle(ReportScheduler.Todo item, RecipientRun result) {
        String detail = result.detail();
        jdbc.sql(
                        "UPDATE report_recipient_run SET state=?,detail=?,report_id=? WHERE"
                                + " plan_id=? AND fired_at=? AND recipient=? AND state='RUNNING'")
                .params(
                        result.state().name(),
                        detail.substring(0, Math.min(detail.length(), MAX_DETAIL)),
                        result.reportId(),
                        item.plan(),
                        Timestamp.from(item.firedAt()),
                        item.member())
                .update();
    }

    @Override
    public List<RecipientRun> progress(String plan, Instant firedAt) {
        return jdbc.sql(PROGRESS + "AND fired_at=? ORDER BY position")
                .params(plan, Timestamp.from(firedAt))
                .query((r, i) -> recipientRun(r))
                .list();
    }

    private static RecipientRun recipientRun(ResultSet r) throws SQLException {
        return new RecipientRun(
                r.getString(1),
                RecipientRun.State.valueOf(r.getString(2)),
                r.getString(3),
                r.getString(4));
    }

    @Override
    public void log(Delivery delivery) {
        jdbc.sql("INSERT INTO report_run(plan_id,payload) VALUES(?,?)")
                .params(delivery.scheduleId(), json.writeValueAsString(delivery))
                .update();
    }

    /** 按收件人生成的运行没有整体结果，由每位收件人的进度汇总得出。 */
    @Override
    public List<Delivery> history(String id) {
        List<Delivery> runs =
                jdbc.sql("SELECT payload FROM report_run WHERE plan_id=? ORDER BY id DESC LIMIT 50")
                        .param(id)
                        .query((r, i) -> json.readValue(r.getString(1), Delivery.class))
                        .list();
        Map<Instant, List<RecipientRun>> members = new LinkedHashMap<>();
        jdbc.sql(PROGRESS + "ORDER BY fired_at,position")
                .param(id)
                .query(r -> {
                    members.computeIfAbsent(r.getTimestamp(5).toInstant(), k -> new ArrayList<>())
                            .add(recipientRun(r));
                });
        return runs.stream()
                .map(d ->
                        d.status() == Delivery.Status.RUNNING
                                ? Delivery.of(
                                        id,
                                        d.firedAt(),
                                        members.getOrDefault(d.firedAt(), List.of()))
                                : d)
                .toList();
    }
}
