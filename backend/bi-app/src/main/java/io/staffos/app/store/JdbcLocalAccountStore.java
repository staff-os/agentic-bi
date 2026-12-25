package io.staffos.app.store;

import io.staffos.common.Scope;
import io.staffos.governance.security.LocalAccount;
import io.staffos.governance.security.LocalAccountStore;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/** JDBC-backed store for local username/password accounts in the {@code local_account} table. */
@Component
public class JdbcLocalAccountStore implements LocalAccountStore {
    private static final String COLUMNS =
            "tenant, username, password_hash, display_name, email, roles, attrs, clearance,"
                    + " workspace, enabled, must_change_password, session_version, last_login_at";

    private final JdbcClient jdbc;
    private final JsonMapper mapper = JsonMapper.builder().build();

    public JdbcLocalAccountStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public Optional<LocalAccount> findByUsername(String tenant, String username) {
        return jdbc.sql(
                        "SELECT "
                                + COLUMNS
                                + " FROM local_account WHERE tenant = ? AND username = ?")
                .params(tenant, username)
                .query(this::mapRow)
                .optional();
    }

    @Override
    public List<LocalAccount> list(String tenant) {
        return jdbc.sql(
                        "SELECT "
                                + COLUMNS
                                + " FROM local_account WHERE tenant = ? ORDER BY username")
                .param(tenant)
                .query(this::mapRow)
                .list();
    }

    @Override
    public List<LocalAccount> lock(String tenant) {
        return jdbc.sql(
                        "SELECT "
                                + COLUMNS
                                + " FROM local_account WHERE tenant = ? ORDER BY username FOR"
                                + " UPDATE")
                .param(tenant)
                .query(this::mapRow)
                .list();
    }

    @Override
    public boolean saveIfAbsent(LocalAccount account, Instant now) {
        Scope s = account.scope();
        if (findByUsername(s.tenant(), s.userId()).isPresent()) {
            return false;
        }
        Timestamp ts = Timestamp.from(now);
        try {
            jdbc.sql(
                            "INSERT INTO local_account (tenant, username, password_hash,"
                                + " display_name, email, roles, attrs, clearance, workspace,"
                                + " enabled, must_change_password, session_version, created_at,"
                                + " updated_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)")
                    .params(
                            s.tenant(),
                            s.userId(),
                            account.passwordHash(),
                            account.displayName(),
                            account.email(),
                            mapper.writeValueAsString(s.roles()),
                            mapper.writeValueAsString(s.attributes()),
                            s.clearance(),
                            s.workspace(),
                            account.enabled(),
                            account.mustChangePassword(),
                            account.sessionVersion(),
                            ts,
                            ts)
                    .update();
            return true;
        } catch (DuplicateKeyException e) {
            return false;
        }
    }

    @Override
    public void update(LocalAccount account, Instant now) {
        Scope s = account.scope();
        jdbc.sql(
                        "UPDATE local_account SET password_hash = ?, display_name = ?, email = ?,"
                            + " roles = ?, attrs = ?, clearance = ?, enabled = ?,"
                            + " must_change_password = ?, session_version = ?, updated_at = ? WHERE"
                            + " tenant = ? AND username = ?")
                .params(
                        account.passwordHash(),
                        account.displayName(),
                        account.email(),
                        mapper.writeValueAsString(s.roles()),
                        mapper.writeValueAsString(s.attributes()),
                        s.clearance(),
                        account.enabled(),
                        account.mustChangePassword(),
                        account.sessionVersion(),
                        Timestamp.from(now),
                        s.tenant(),
                        s.userId())
                .update();
    }

    @Override
    public boolean changePassword(LocalAccount checked, String passwordHash, Instant now) {
        return jdbc.sql(
                                "UPDATE local_account SET password_hash = ?, must_change_password ="
                                    + " FALSE, session_version = session_version + 1, updated_at ="
                                    + " ? WHERE tenant = ? AND username = ? AND session_version = ?"
                                    + " AND enabled = TRUE")
                        .params(
                                passwordHash,
                                Timestamp.from(now),
                                checked.scope().tenant(),
                                checked.username(),
                                checked.sessionVersion())
                        .update()
                == 1;
    }

    @Override
    public void recordLogin(String tenant, String username, Instant now) {
        jdbc.sql("UPDATE local_account SET last_login_at = ? WHERE tenant = ? AND username = ?")
                .params(Timestamp.from(now), tenant, username)
                .update();
    }

    @Override
    public long count(String tenant) {
        return jdbc.sql("SELECT COUNT(*) FROM local_account WHERE tenant = ?")
                .param(tenant)
                .query(Long.class)
                .single();
    }

    private LocalAccount mapRow(ResultSet rs, int row) throws SQLException {
        List<String> roles =
                mapper.readValue(rs.getString("roles"), new TypeReference<List<String>>() {});
        Map<String, List<String>> attrs =
                mapper.readValue(
                        rs.getString("attrs"), new TypeReference<Map<String, List<String>>>() {});
        Scope scope =
                new Scope(
                        rs.getString("tenant"),
                        rs.getString("workspace"),
                        rs.getString("username"),
                        new LinkedHashSet<>(roles),
                        attrs,
                        rs.getInt("clearance"));
        Timestamp login = rs.getTimestamp("last_login_at");
        return new LocalAccount(
                scope,
                rs.getString("password_hash"),
                rs.getString("display_name"),
                rs.getString("email"),
                rs.getBoolean("enabled"),
                rs.getBoolean("must_change_password"),
                rs.getLong("session_version"),
                login == null ? null : login.toInstant());
    }
}
