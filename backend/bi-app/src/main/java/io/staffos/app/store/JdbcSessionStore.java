package io.staffos.app.store;

import io.staffos.agent.Session;
import io.staffos.agent.SessionStore;
import java.sql.Timestamp;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/** Sessions in the chat_session table. */
@Component
public class JdbcSessionStore implements SessionStore {
    private final JdbcClient jdbc;
    private final tools.jackson.databind.json.JsonMapper json =
            tools.jackson.databind.json.JsonMapper.builder().build();

    @Override
    public void startAnalysis(String id, Analysis analysis) {
        jdbc.sql("INSERT INTO analysis_run(id,session_id,payload,state) VALUES(?,?,?,?)")
                .params(
                        id,
                        analysis.sessionId(),
                        json.writeValueAsString(analysis),
                        RunState.RUNNING.name())
                .update();
    }

    @Override
    public Optional<Analysis> analysis(String id) {
        return jdbc.sql("SELECT payload FROM analysis_run WHERE id=?")
                .param(id)
                .query((rs, i) -> json.readValue(rs.getString(1), Analysis.class))
                .optional();
    }

    @Override
    public RunState runState(String id) {
        return jdbc.sql("SELECT state FROM analysis_run WHERE id=?")
                .param(id)
                .query((rs, i) -> RunState.valueOf(rs.getString(1)))
                .optional()
                .orElse(RunState.STOPPED);
    }

    @Override
    public boolean transition(String id, RunState from, RunState to) {
        return jdbc.sql("UPDATE analysis_run SET state=? WHERE id=? AND state=?")
                        .params(to.name(), id, from.name())
                        .update()
                == 1;
    }

    @Override
    public void propose(String id, Proposal p) {
        jdbc.sql("INSERT INTO pending_analysis(id,session_id,payload) VALUES(?,?,?)")
                .params(id, p.sessionId(), json.writeValueAsString(p))
                .update();
    }

    @Override
    public Optional<Proposal> proposal(String id) {
        return jdbc.sql("SELECT payload FROM pending_analysis WHERE id=?")
                .param(id)
                .query((rs, i) -> json.readValue(rs.getString(1), Proposal.class))
                .optional();
    }

    @Override
    public boolean claim(String id) {
        return jdbc.sql("UPDATE pending_analysis SET claimed=TRUE WHERE id=? AND claimed=FALSE")
                        .param(id)
                        .update()
                == 1;
    }

    @Override
    public void release(String id) {
        jdbc.sql("UPDATE pending_analysis SET claimed=FALSE WHERE id=?").param(id).update();
    }

    public JdbcSessionStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public void save(Session s) {
        jdbc.sql(
                        "INSERT INTO chat_session (id, tenant, owner, title, created_at) VALUES (?,"
                                + " ?, ?, ?, ?)")
                .params(s.id(), s.tenant(), s.owner(), s.title(), Timestamp.from(s.createdAt()))
                .update();
    }

    @Override
    public Optional<Session> find(String id) {
        return jdbc.sql(
                        "SELECT id, tenant, owner, title, created_at, pinned FROM chat_session"
                                + " WHERE id = ?")
                .param(id)
                .query(JdbcSessionStore::row)
                .optional();
    }

    @Override
    public List<Session> byOwner(String tenant, String owner) {
        return jdbc.sql(
                        "SELECT id, tenant, owner, title, created_at, pinned FROM chat_session"
                                + " WHERE tenant = ? AND owner = ? ORDER BY pinned DESC, created_at"
                                + " DESC")
                .params(tenant, owner)
                .query(JdbcSessionStore::row)
                .list();
    }

    static Session row(java.sql.ResultSet rs, int n) throws java.sql.SQLException {
        return new Session(
                rs.getString("id"),
                rs.getString("tenant"),
                rs.getString("owner"),
                rs.getString("title"),
                rs.getTimestamp("created_at").toInstant(),
                rs.getBoolean("pinned"));
    }

    @Override
    public void update(Session s) {
        jdbc.sql("UPDATE chat_session SET title = ?, pinned = ? WHERE id = ?")
                .params(s.title(), s.pinned(), s.id())
                .update();
    }

    @Override
    public void delete(String id) {
        jdbc.sql("DELETE FROM chat_session WHERE id = ?").param(id).update();
    }
}
