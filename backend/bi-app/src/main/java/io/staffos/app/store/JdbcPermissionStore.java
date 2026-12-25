package io.staffos.app.store;

import io.staffos.permission.ExportSetting;
import io.staffos.permission.PermissionStore;
import io.staffos.permission.PolicyRecord;
import io.staffos.permission.TimedMembership;
import io.staffos.permission.UserGrant;
import io.staffos.permission.UserGroup;
import io.staffos.query.acl.DatasetPolicy;
import io.staffos.query.acl.DatasetPolicy.Targets;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.RowCallbackHandler;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/** Groups, grants and dataset policies in the perm_* tables. */
@Component
public class JdbcPermissionStore implements PermissionStore {
    private static final TypeReference<List<String>> LIST = new TypeReference<>() {};
    private static final TypeReference<Map<String, List<String>>> ATTRS = new TypeReference<>() {};
    private static final String GROUP_COLUMNS =
            "tenant, id, name, description, members, attrs, clearance, version, updated_by,"
                    + " updated_at,parent_id, external_groups";

    private final JdbcClient jdbc;
    private final JsonMapper json = JsonMapper.builder().build();

    public JdbcPermissionStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public List<UserGroup> groups(String tenant) {
        return jdbc.sql(
                        "SELECT "
                                + GROUP_COLUMNS
                                + " FROM perm_group WHERE tenant = ? ORDER BY name")
                .param(tenant)
                .query(this::group)
                .list();
    }

    @Override
    public Optional<UserGroup> group(String tenant, String id) {
        return jdbc.sql("SELECT " + GROUP_COLUMNS + " FROM perm_group WHERE tenant = ? AND id = ?")
                .params(tenant, id)
                .query(this::group)
                .optional();
    }

    @Override
    public void insertGroup(UserGroup g) {
        jdbc.sql(
                        "INSERT INTO perm_group ("
                                + GROUP_COLUMNS
                                + ") VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)")
                .params(
                        g.tenant(),
                        g.id(),
                        g.name(),
                        g.description(),
                        json.writeValueAsString(g.members()),
                        json.writeValueAsString(g.attrs()),
                        g.clearance(),
                        g.version(),
                        g.updatedBy(),
                        Timestamp.from(g.updatedAt()),
                        g.parentId(),
                        json.writeValueAsString(g.externalGroups()))
                .update();
    }

    @Override
    public boolean updateGroup(UserGroup g, long expected) {
        return jdbc.sql(
                                "UPDATE perm_group SET name = ?, description = ?, members = ?,"
                                        + " attrs = ?, clearance = ?, version = ?, updated_by = ?,"
                                        + " updated_at = ?,parent_id=?, external_groups = ? WHERE"
                                        + " tenant = ? AND id = ? AND version = ?")
                        .params(
                                g.name(),
                                g.description(),
                                json.writeValueAsString(g.members()),
                                json.writeValueAsString(g.attrs()),
                                g.clearance(),
                                g.version(),
                                g.updatedBy(),
                                Timestamp.from(g.updatedAt()),
                                g.parentId(),
                                json.writeValueAsString(g.externalGroups()),
                                g.tenant(),
                                g.id(),
                                expected)
                        .update()
                == 1;
    }

    @Override
    public void deleteGroup(String tenant, String id) {
        jdbc.sql("DELETE FROM perm_group WHERE tenant = ? AND id = ?").params(tenant, id).update();
    }

    @Override
    public Map<String, Set<String>> external(String tenant) {
        Map<String, Set<String>> out = new HashMap<>();
        jdbc.sql("SELECT user_id, names FROM perm_external WHERE tenant = ?")
                .param(tenant)
                .query(
                        (RowCallbackHandler)
                                rs ->
                                        out.put(
                                                rs.getString("user_id"),
                                                new LinkedHashSet<>(
                                                        json.readValue(
                                                                rs.getString("names"), LIST))));
        return out;
    }

    @Override
    public void saveExternal(String tenant, String userId, Set<String> names, Instant at) {
        String text = json.writeValueAsString(names);
        String update =
                "UPDATE perm_external SET names = ?, updated_at = ? WHERE tenant = ? AND user_id ="
                        + " ?";
        Timestamp when = Timestamp.from(at);
        if (jdbc.sql(update).params(text, when, tenant, userId).update() > 0) {
            return;
        }
        try {
            jdbc.sql(
                            "INSERT INTO perm_external (tenant, user_id, names, updated_at) VALUES"
                                    + " (?, ?, ?, ?)")
                    .params(tenant, userId, text, when)
                    .update();
        } catch (DuplicateKeyException e) {
            // 同一个人同时在两处首次登录，以后一次为准
            jdbc.sql(update).params(text, when, tenant, userId).update();
        }
    }

    @Override
    public List<TimedMembership> memberships(String tenant, Instant now) {
        return jdbc.sql(
                        "SELECT tenant, group_id, user_id, starts_at, ends_at, granted_by FROM"
                            + " perm_membership WHERE tenant = ? AND ends_at > ? ORDER BY ends_at")
                .params(tenant, Timestamp.from(now))
                .query((rs, n) ->
                        new TimedMembership(
                                rs.getString("tenant"),
                                rs.getString("group_id"),
                                rs.getString("user_id"),
                                rs.getTimestamp("starts_at").toInstant(),
                                rs.getTimestamp("ends_at").toInstant(),
                                rs.getString("granted_by")))
                .list();
    }

    /** 替换时清空提醒标记，续期后会按新的到期时间再提醒一次。 */
    @Override
    public void saveMembership(TimedMembership m) {
        int updated =
                jdbc.sql(
                                "UPDATE perm_membership SET starts_at = ?, ends_at = ?, granted_by"
                                    + " = ?, notified_at = NULL WHERE tenant = ? AND group_id = ?"
                                    + " AND user_id = ?")
                        .params(
                                Timestamp.from(m.startsAt()),
                                Timestamp.from(m.endsAt()),
                                m.grantedBy(),
                                m.tenant(),
                                m.groupId(),
                                m.userId())
                        .update();
        if (updated == 0) {
            jdbc.sql(
                            "INSERT INTO perm_membership (tenant, group_id, user_id, starts_at,"
                                    + " ends_at, granted_by) VALUES (?, ?, ?, ?, ?, ?)")
                    .params(
                            m.tenant(),
                            m.groupId(),
                            m.userId(),
                            Timestamp.from(m.startsAt()),
                            Timestamp.from(m.endsAt()),
                            m.grantedBy())
                    .update();
        }
    }

    @Override
    public boolean deleteMembership(String tenant, String groupId, String userId) {
        return jdbc.sql(
                                "DELETE FROM perm_membership WHERE tenant = ? AND group_id = ? AND"
                                        + " user_id = ?")
                        .params(tenant, groupId, userId)
                        .update()
                == 1;
    }

    @Override
    public List<UserGrant> grants(String tenant) {
        return jdbc.sql(
                        "SELECT tenant, user_id, attrs, clearance, updated_by, updated_at"
                                + " FROM perm_user_grant WHERE tenant = ? ORDER BY user_id")
                .param(tenant)
                .query((rs, n) ->
                        new UserGrant(
                                rs.getString("tenant"),
                                rs.getString("user_id"),
                                json.readValue(rs.getString("attrs"), ATTRS),
                                clearance(rs),
                                rs.getString("updated_by"),
                                rs.getTimestamp("updated_at").toInstant()))
                .list();
    }

    @Override
    public void saveGrant(UserGrant g) {
        String attrs = json.writeValueAsString(g.attrs());
        int updated =
                jdbc.sql(
                                "UPDATE perm_user_grant SET attrs = ?, clearance = ?, updated_by ="
                                        + " ?, updated_at = ? WHERE tenant = ? AND user_id = ?")
                        .params(
                                attrs,
                                g.clearance(),
                                g.updatedBy(),
                                Timestamp.from(g.updatedAt()),
                                g.tenant(),
                                g.userId())
                        .update();
        if (updated == 0) {
            jdbc.sql(
                            "INSERT INTO perm_user_grant (tenant, user_id, attrs, clearance,"
                                    + " updated_by, updated_at) VALUES (?, ?, ?, ?, ?, ?)")
                    .params(
                            g.tenant(),
                            g.userId(),
                            attrs,
                            g.clearance(),
                            g.updatedBy(),
                            Timestamp.from(g.updatedAt()))
                    .update();
        }
    }

    @Override
    public void deleteGrant(String tenant, String userId) {
        jdbc.sql("DELETE FROM perm_user_grant WHERE tenant = ? AND user_id = ?")
                .params(tenant, userId)
                .update();
    }

    @Override
    public List<PolicyRecord> policies(String tenant) {
        return jdbc.sql(
                        "SELECT tenant, dataset, body, version, updated_by, updated_at"
                                + " FROM perm_dataset_policy WHERE tenant = ?")
                .param(tenant)
                .query((rs, n) ->
                        new PolicyRecord(
                                rs.getString("tenant"),
                                rs.getString("dataset"),
                                json.readValue(rs.getString("body"), DatasetPolicy.class),
                                rs.getLong("version"),
                                rs.getString("updated_by"),
                                rs.getTimestamp("updated_at").toInstant()))
                .list();
    }

    @Override
    public boolean savePolicy(PolicyRecord p, long expected) {
        String body = json.writeValueAsString(p.policy());
        Timestamp at = Timestamp.from(p.updatedAt());
        if (expected == 0) {
            try {
                jdbc.sql(
                                "INSERT INTO perm_dataset_policy (tenant, dataset, body, version,"
                                        + " updated_by, updated_at) VALUES (?, ?, ?, ?, ?, ?)")
                        .params(p.tenant(), p.dataset(), body, p.version(), p.updatedBy(), at)
                        .update();
                return true;
            } catch (DuplicateKeyException e) {
                return false;
            }
        }
        return jdbc.sql(
                                "UPDATE perm_dataset_policy SET body = ?, version = ?, updated_by ="
                                        + " ?, updated_at = ? WHERE tenant = ? AND dataset = ? AND"
                                        + " version = ?")
                        .params(
                                body,
                                p.version(),
                                p.updatedBy(),
                                at,
                                p.tenant(),
                                p.dataset(),
                                expected)
                        .update()
                == 1;
    }

    @Override
    public Optional<ExportSetting> export(String tenant) {
        return jdbc.sql(
                        "SELECT restricted, allowed, version, updated_by, updated_at FROM"
                                + " perm_export WHERE tenant = ?")
                .param(tenant)
                .query((rs, n) ->
                        new ExportSetting(
                                rs.getBoolean("restricted"),
                                json.readValue(rs.getString("allowed"), Targets.class),
                                rs.getLong("version"),
                                rs.getString("updated_by"),
                                rs.getTimestamp("updated_at").toInstant()))
                .optional();
    }

    @Override
    public boolean saveExport(String tenant, ExportSetting s, long expected) {
        String allowed = json.writeValueAsString(s.allowed());
        Timestamp at = Timestamp.from(Objects.requireNonNull(s.updatedAt()));
        if (expected == 0) {
            try {
                jdbc.sql(
                                "INSERT INTO perm_export (tenant, restricted, allowed, version,"
                                        + " updated_by, updated_at) VALUES (?, ?, ?, ?, ?, ?)")
                        .params(tenant, s.restricted(), allowed, s.version(), s.updatedBy(), at)
                        .update();
                return true;
            } catch (DuplicateKeyException e) {
                return false;
            }
        }
        return jdbc.sql(
                                "UPDATE perm_export SET restricted = ?, allowed = ?, version = ?,"
                                    + " updated_by = ?, updated_at = ? WHERE tenant = ? AND version"
                                    + " = ?")
                        .params(
                                s.restricted(),
                                allowed,
                                s.version(),
                                s.updatedBy(),
                                at,
                                tenant,
                                expected)
                        .update()
                == 1;
    }

    @Override
    public long revision(String tenant) {
        return jdbc.sql("SELECT revision FROM perm_revision WHERE tenant = ?")
                .param(tenant)
                .query(Long.class)
                .optional()
                .orElse(0L);
    }

    @Override
    public void bump(String tenant) {
        for (int attempt = 0; attempt < 3; attempt++) {
            if (jdbc.sql("UPDATE perm_revision SET revision = revision + 1 WHERE tenant = ?")
                            .param(tenant)
                            .update()
                    == 1) {
                return;
            }
            try {
                jdbc.sql("INSERT INTO perm_revision (tenant, revision) VALUES (?, 1)")
                        .param(tenant)
                        .update();
                return;
            } catch (DuplicateKeyException e) {
                // another instance inserted it first; update it on the next attempt
            }
        }
    }

    private UserGroup group(ResultSet rs, int n) throws SQLException {
        String external = rs.getString("external_groups");
        return new UserGroup(
                rs.getString("tenant"),
                rs.getString("id"),
                rs.getString("name"),
                rs.getString("description"),
                json.readValue(rs.getString("members"), LIST),
                json.readValue(rs.getString("attrs"), ATTRS),
                clearance(rs),
                rs.getLong("version"),
                rs.getString("updated_by"),
                rs.getTimestamp("updated_at").toInstant(),
                rs.getString("parent_id"),
                external == null ? List.of() : json.readValue(external, LIST));
    }

    private static Integer clearance(ResultSet rs) throws SQLException {
        int c = rs.getInt("clearance");
        return rs.wasNull() ? null : c;
    }
}
