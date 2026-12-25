package io.staffos.app.store;

import io.staffos.governance.audit.AuditRecord;
import io.staffos.governance.audit.AuditSink;
import java.sql.Timestamp;
import java.util.List;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** Audit records in the audit_log table. */
@Component
public class JdbcAuditSink implements AuditSink {
    private final JdbcClient jdbc;

    public JdbcAuditSink(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void record(AuditRecord r) {
        jdbc.sql(
                        "INSERT INTO audit_log (at, tenant, user_id, action, target, outcome,"
                                + " millis) VALUES (?, ?, ?, ?, ?, ?, ?)")
                .params(
                        Timestamp.from(r.at()),
                        r.tenant(),
                        r.user(),
                        r.action(),
                        truncate(r.target()),
                        r.outcome(),
                        r.millis())
                .update();
    }

    /** The latest records of a tenant, newest first. */
    public List<AuditRecord> latest(String tenant, int limit) {
        return jdbc.sql(
                        "SELECT at, tenant, user_id, action, target, outcome, millis FROM audit_log"
                                + " WHERE tenant = ? ORDER BY id DESC LIMIT "
                                + Math.max(1, Math.min(limit, 500)))
                .param(tenant)
                .query((rs, n) ->
                        new AuditRecord(
                                rs.getTimestamp("at").toInstant(),
                                rs.getString("tenant"),
                                rs.getString("user_id"),
                                rs.getString("action"),
                                rs.getString("target"),
                                rs.getString("outcome"),
                                rs.getLong("millis")))
                .list();
    }

    /** The latest records of actions in a family (e.g. {@code datasource.}) on one target. */
    public List<AuditRecord> forTarget(
            String tenant, String actionPrefix, String target, int limit) {
        return jdbc.sql(
                        "SELECT at, tenant, user_id, action, target, outcome, millis FROM audit_log"
                            + " WHERE tenant = ? AND target = ? AND action LIKE ? ORDER BY id DESC"
                            + " LIMIT "
                                + Math.max(1, Math.min(limit, 500)))
                .params(tenant, target, actionPrefix + "%")
                .query((rs, n) ->
                        new AuditRecord(
                                rs.getTimestamp("at").toInstant(),
                                rs.getString("tenant"),
                                rs.getString("user_id"),
                                rs.getString("action"),
                                rs.getString("target"),
                                rs.getString("outcome"),
                                rs.getLong("millis")))
                .list();
    }

    private static String truncate(String s) {
        return s.length() <= 256 ? s : s.substring(0, 256);
    }
}
