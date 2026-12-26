package io.staffos.app.intelligence;

import io.staffos.common.Scope;
import io.staffos.goal.GoalImport;
import io.staffos.goal.GoalImport.GoalLine;
import io.staffos.goal.GoalTimeline;
import io.staffos.goal.GoalTimeline.Event;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/** 一份不可变候选的组织、映射、曲线始终同事务写入。 */
@Component
final class GoalRows {
    private final JdbcClient db;
    private final JdbcTemplate jdbc;

    GoalRows(JdbcClient db, JdbcTemplate jdbc) {
        this.db = db;
        this.jdbc = jdbc;
    }

    void write(Scope who, String id, long rev, GoalImport.Batch batch, String orgRev) {
        List<Object[]> lines = new ArrayList<>();
        List<Object[]> members = new ArrayList<>();
        List<Object[]> curves = new ArrayList<>();
        for (GoalLine line : batch.lines()) {
            var key = line.orgCode();
            boolean parent = batch.unallocated().containsKey(key);
            lines.add(
                    new Object[] {
                        who.tenant(),
                        id,
                        rev,
                        key,
                        line.parentCode(),
                        line.amount(),
                        parent ? "TOTAL" : "LEAF",
                        orgRev
                    });
            if (!parent) {
                members.add(new Object[] {who.tenant(), id, rev, key, key, key});
            }
            if (!line.parentCode().isEmpty()) {
                members.add(new Object[] {who.tenant(), id, rev, line.parentCode(), key, key});
            }
        }
        batch.curves()
                .forEach((key, points) ->
                        points.forEach((day, value) ->
                                curves.add(new Object[] {who.tenant(), id, rev, key, day, value})));
        jdbc.batchUpdate(
                "INSERT INTO"
                    + " goal_line(tenant,plan_id,rev,org_id,parent_id,amount,coverage_kind,org_binding_ref)"
                    + " VALUES(?,?,?,?,?,?,?,?)",
                lines);
        jdbc.batchUpdate(
                "INSERT INTO"
                    + " goal_org_member(tenant,plan_id,rev,org_id,member_id,dimension_value_ref)"
                    + " VALUES(?,?,?,?,?,?)",
                members);
        if (!curves.isEmpty()) {
            jdbc.batchUpdate(
                    "INSERT INTO"
                        + " goal_curve(tenant,plan_id,rev,org_id,business_date,planned_cumulative)"
                        + " VALUES(?,?,?,?,?,?)",
                    curves);
        }
    }

    List<GoalLine> lines(Scope who, String id, long rev) {
        return db.sql(
                        "SELECT org_id,parent_id,amount FROM goal_line WHERE tenant=? AND plan_id=?"
                                + " AND rev=? ORDER BY org_id")
                .params(who.tenant(), id, rev)
                .query((rs, n) ->
                        new GoalLine(rs.getString(1), rs.getString(2), rs.getBigDecimal(3)))
                .list();
    }

    static Map<String, BigDecimal> residue(List<GoalLine> lines) {
        var total = new TreeMap<String, BigDecimal>();
        for (var line : lines) {
            if (!line.parentCode().isEmpty()) {
                total.merge(line.parentCode(), line.amount().negate(), BigDecimal::add);
            }
        }
        lines.forEach(
                line -> total.computeIfPresent(line.orgCode(), (k, v) -> v.add(line.amount())));
        return total;
    }

    List<Event> events(Scope who, String id) {
        return db.sql("SELECT * FROM goal_event WHERE tenant=? AND plan_id=? ORDER BY event_no")
                .params(who.tenant(), id)
                .query((rs, n) ->
                        new Event(
                                rs.getLong("event_no"),
                                rs.getLong("rev"),
                                GoalTimeline.Kind.valueOf(rs.getString("kind")),
                                rs.getTimestamp("published_at").toInstant(),
                                rs.getTimestamp("effective_at").toInstant()))
                .list();
    }

    List<String> members(Scope who, String id, long rev, String org) {
        return db.sql(
                        "SELECT dimension_value_ref FROM goal_org_member WHERE tenant=? AND"
                                + " plan_id=? AND rev=? AND org_id=? ORDER BY member_id")
                .params(who.tenant(), id, rev, org)
                .query(String.class)
                .list();
    }

    Map<LocalDate, BigDecimal> curve(Scope who, String id, long rev, String org) {
        var points = new TreeMap<LocalDate, BigDecimal>();
        db.sql(
                        "SELECT business_date,planned_cumulative FROM goal_curve WHERE tenant=? AND"
                                + " plan_id=? AND rev=? AND org_id=?")
                .params(who.tenant(), id, rev, org)
                .query((rs, n) -> Map.entry(rs.getObject(1, LocalDate.class), rs.getBigDecimal(2)))
                .list()
                .forEach(point -> points.put(point.getKey(), point.getValue()));
        return Map.copyOf(points);
    }

    void copy(Scope who, String id, long rev, long source) {
        // 父表必须先于成员与曲线复制。Map.of 的遍历顺序不受保证。
        for (var entry :
                List.of(
                        Map.entry(
                                "goal_line",
                                "org_id,parent_id,amount,coverage_kind,org_binding_ref"),
                        Map.entry("goal_org_member", "org_id,member_id,dimension_value_ref"),
                        Map.entry("goal_curve", "org_id,business_date,planned_cumulative"))) {
            db.sql(
                            "INSERT INTO "
                                    + entry.getKey()
                                    + "(tenant,plan_id,rev,"
                                    + entry.getValue()
                                    + ") SELECT tenant,plan_id,?,"
                                    + entry.getValue()
                                    + " FROM "
                                    + entry.getKey()
                                    + " WHERE tenant=? AND plan_id=? AND rev=?")
                    .params(rev, who.tenant(), id, source)
                    .update();
        }
    }
}
