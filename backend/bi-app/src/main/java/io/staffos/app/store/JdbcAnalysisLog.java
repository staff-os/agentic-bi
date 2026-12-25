package io.staffos.app.store;

import io.staffos.monitor.AlertAnalyst.State;
import io.staffos.monitor.AnalysisLog;
import java.sql.Date;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Optional;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/** Automatic analyses of alerts in the metadata database. */
@Component
public class JdbcAnalysisLog implements AnalysisLog {
    private static final String ONE = " WHERE tenant = ? AND user_id = ? AND finding = ?";

    private final JdbcClient jdbc;

    public JdbcAnalysisLog(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public Optional<Entry> find(String tenant, String user, String finding) {
        return jdbc.sql("SELECT result, verdict FROM alert_analysis" + ONE)
                .params(tenant, user, finding)
                .query((rs, row) -> {
                    String verdict = rs.getString("verdict");
                    return new Entry(
                            rs.getString("result"),
                            verdict == null ? null : State.valueOf(verdict));
                })
                .optional();
    }

    @Override
    public boolean begin(
            String tenant, String user, String finding, LocalDate day, Instant at, int limit) {
        try {
            jdbc.sql(
                            "INSERT INTO alert_analysis (tenant, user_id, finding, made_on,"
                                    + " created_at) VALUES (?, ?, ?, ?, ?)")
                    .params(tenant, user, finding, Date.valueOf(day), Timestamp.from(at))
                    .update();
        } catch (DuplicateKeyException e) {
            return false;
        }
        // 先占位再计数，同时检查的两条规则不会一起越过上限。
        int today =
                jdbc.sql(
                                "SELECT COUNT(*) FROM alert_analysis"
                                        + " WHERE tenant = ? AND user_id = ? AND made_on = ?")
                        .params(tenant, user, Date.valueOf(day))
                        .query(Integer.class)
                        .single();
        if (today > limit) {
            drop(tenant, user, finding);
            return false;
        }
        return true;
    }

    @Override
    public void finish(String tenant, String user, String finding, State verdict, String text) {
        jdbc.sql("UPDATE alert_analysis SET result = ?, verdict = ?" + ONE)
                .params(text, verdict.name(), tenant, user, finding)
                .update();
    }

    @Override
    public void drop(String tenant, String user, String finding) {
        jdbc.sql("DELETE FROM alert_analysis" + ONE).params(tenant, user, finding).update();
    }

    @Override
    public void purge(Instant before) {
        jdbc.sql("DELETE FROM alert_analysis WHERE created_at < ?")
                .param(Timestamp.from(before))
                .update();
    }
}
