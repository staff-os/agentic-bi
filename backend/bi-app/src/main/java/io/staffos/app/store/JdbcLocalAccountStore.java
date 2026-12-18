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
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/** JDBC-backed store for local username/password accounts in the {@code local_account} table. */
@Component
public class JdbcLocalAccountStore implements LocalAccountStore {
  private static final String COLUMNS =
      "tenant, username, password_hash, display_name, email, roles, attrs, clearance, workspace,"
          + " enabled";

  private final JdbcClient jdbc;
  private final JsonMapper mapper = JsonMapper.builder().build();

  public JdbcLocalAccountStore(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  @Override
  public Optional<LocalAccount> findByUsername(String tenant, String username) {
    return jdbc.sql("SELECT " + COLUMNS + " FROM local_account WHERE tenant = ? AND username = ?")
        .params(tenant, username)
        .query(this::mapRow)
        .optional();
  }

  @Override
  public boolean saveIfAbsent(LocalAccount account, Instant now) {
    Scope s = account.scope();
    long exists =
        jdbc.sql("SELECT COUNT(*) FROM local_account WHERE tenant = ? AND username = ?")
            .params(s.tenant(), s.userId())
            .query(Long.class)
            .single();
    if (exists > 0) {
      return false;
    }
    Timestamp ts = Timestamp.from(now);
    jdbc.sql(
            "INSERT INTO local_account ("
                + COLUMNS
                + ", created_at, updated_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)")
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
            ts,
            ts)
        .update();
    return true;
  }

  @Override
  public void updatePassword(String tenant, String username, String passwordHash, Instant now) {
    jdbc.sql(
            "UPDATE local_account SET password_hash = ?, updated_at = ?"
                + " WHERE tenant = ? AND username = ?")
        .params(passwordHash, Timestamp.from(now), tenant, username)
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
        mapper.readValue(rs.getString("attrs"), new TypeReference<Map<String, List<String>>>() {});
    Scope scope =
        new Scope(
            rs.getString("tenant"),
            rs.getString("workspace"),
            rs.getString("username"),
            new LinkedHashSet<>(roles),
            attrs,
            rs.getInt("clearance"));
    return new LocalAccount(
        scope,
        rs.getString("password_hash"),
        rs.getString("display_name"),
        rs.getString("email"),
        rs.getBoolean("enabled"));
  }
}
