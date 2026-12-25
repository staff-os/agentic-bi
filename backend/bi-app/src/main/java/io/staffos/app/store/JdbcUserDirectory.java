package io.staffos.app.store;

import io.staffos.common.Scope;
import io.staffos.common.directory.UserDirectory;
import io.staffos.common.directory.UserProfile;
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

/** The user directory in the user_profile table. */
@Component
public class JdbcUserDirectory implements UserDirectory {
    private static final String COLUMNS =
            "tenant, user_id, name, email, roles, attrs, clearance, workspace, seen_at";

    /**
     * Disabled built-in accounts read as not seen for ages: nothing runs or is sent on their behalf,
     * while groups and grants that name them stay editable.
     */
    private static final String SELECT =
            "SELECT "
                    + COLUMNS
                    + ", (SELECT a.enabled FROM local_account a WHERE a.tenant ="
                    + " user_profile.tenant AND a.username = user_profile.user_id) AS"
                    + " account_enabled FROM user_profile";

    private final JdbcClient jdbc;
    private final JsonMapper mapper = JsonMapper.builder().build();

    public JdbcUserDirectory(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public void record(UserProfile p) {
        Scope s = p.scope();
        int changed =
                jdbc.sql(
                                "UPDATE user_profile SET name = ?, email = ?, roles = ?, attrs = ?,"
                                    + " clearance = ?, workspace = ?, seen_at = ? WHERE tenant = ?"
                                    + " AND user_id = ?")
                        .params(
                                p.name(),
                                p.email(),
                                mapper.writeValueAsString(s.roles()),
                                mapper.writeValueAsString(s.attributes()),
                                s.clearance(),
                                s.workspace(),
                                Timestamp.from(p.seenAt()),
                                s.tenant(),
                                s.userId())
                        .update();
        if (changed == 0) {
            jdbc.sql(
                            "INSERT INTO user_profile ("
                                    + COLUMNS
                                    + ") VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)")
                    .params(
                            s.tenant(),
                            s.userId(),
                            p.name(),
                            p.email(),
                            mapper.writeValueAsString(s.roles()),
                            mapper.writeValueAsString(s.attributes()),
                            s.clearance(),
                            s.workspace(),
                            Timestamp.from(p.seenAt()))
                    .update();
        }
    }

    @Override
    public Optional<UserProfile> find(String tenant, String userId) {
        return jdbc.sql(SELECT + " WHERE tenant = ? AND user_id = ?")
                .params(tenant, userId)
                .query(this::profile)
                .optional();
    }

    @Override
    public List<UserProfile> list(String tenant) {
        return jdbc.sql(SELECT + " WHERE tenant = ? ORDER BY user_id")
                .param(tenant)
                .query(this::profile)
                .list();
    }

    private UserProfile profile(ResultSet rs, int row) throws SQLException {
        List<String> roles =
                mapper.readValue(rs.getString("roles"), new TypeReference<List<String>>() {});
        Map<String, List<String>> attrs =
                mapper.readValue(
                        rs.getString("attrs"), new TypeReference<Map<String, List<String>>>() {});
        Scope scope =
                new Scope(
                        rs.getString("tenant"),
                        rs.getString("workspace"),
                        rs.getString("user_id"),
                        new LinkedHashSet<>(roles),
                        attrs,
                        rs.getInt("clearance"));
        boolean disabled = !rs.getBoolean("account_enabled") && !rs.wasNull();
        return new UserProfile(
                scope,
                rs.getString("name"),
                rs.getString("email"),
                disabled ? Instant.EPOCH : rs.getTimestamp("seen_at").toInstant());
    }
}
