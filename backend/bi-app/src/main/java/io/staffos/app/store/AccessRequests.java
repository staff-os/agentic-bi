package io.staffos.app.store;

import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.common.Scope;
import io.staffos.permission.PermissionService;
import io.staffos.permission.PermissionStore;
import io.staffos.permission.TimedMembership;
import io.staffos.permission.UserGroup;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class AccessRequests {
    private final JdbcClient jdbc;
    private final PermissionStore store;
    private final PermissionService permissions;

    public AccessRequests(JdbcClient jdbc, PermissionStore store, PermissionService permissions) {
        this.jdbc = jdbc;
        this.store = store;
        this.permissions = permissions;
    }

    /**
     * 可以申请的用户组。
     *
     * @param id 用户组
     * @param name 名称
     * @param endsAt 已有临时权限时为到期时间，此时申请的是续期
     */
    public record Option(String id, String name, @Nullable Instant endsAt) {}

    /**
     * 一条申请。
     *
     * @param days 申请的天数，空表示长期
     * @param renewal 提交时已有临时权限，通过后在原到期时间上顺延
     */
    public record Request(
            String id,
            String groupId,
            String groupName,
            long version,
            String applicant,
            String reason,
            String state,
            String reviewer,
            Instant createdAt,
            @Nullable Integer days,
            boolean renewal) {}

    /**
     * 提交的申请。
     *
     * @param days 天数，空表示长期
     */
    public record Submission(String groupId, String reason, @Nullable Integer days) {}

    public List<Option> options(Scope scope) {
        return store.groups(scope.tenant()).stream()
                .filter(g -> !g.members().contains(scope.userId()))
                .map(g ->
                        new Option(
                                g.id(),
                                g.name(),
                                permissions
                                        .temporary(scope.tenant(), g.id(), scope.userId())
                                        .map(TimedMembership::endsAt)
                                        .orElse(null)))
                .filter(o -> o.endsAt() != null || !scope.groups().contains(o.id()))
                .toList();
    }

    public List<Request> list(Scope scope, boolean review) {
        if (review) {
            PermissionService.requireAdmin(scope);
        }
        return jdbc.sql(
                        "SELECT * FROM perm_request WHERE tenant=? AND (applicant=? OR ?=1) ORDER"
                                + " BY CASE WHEN state='PENDING' THEN 0 ELSE 1 END,created_at DESC"
                                + " LIMIT 200")
                .params(scope.tenant(), scope.userId(), review ? 1 : 0)
                .query((rs, n) ->
                        new Request(
                                rs.getString("id"),
                                rs.getString("group_id"),
                                rs.getString("group_name"),
                                rs.getLong("group_version"),
                                rs.getString("applicant"),
                                rs.getString("reason"),
                                rs.getString("state"),
                                rs.getString("reviewer"),
                                rs.getTimestamp("created_at").toInstant(),
                                rs.getObject("days", Integer.class),
                                rs.getBoolean("renewal")))
                .list();
    }

    public void lockGroups(Scope scope) {
        PermissionService.requireAdmin(scope);
        jdbc.sql("SELECT id FROM perm_group WHERE tenant=? ORDER BY id FOR UPDATE")
                .param(scope.tenant())
                .query(String.class)
                .list();
    }

    @Transactional
    public void submit(Scope scope, Submission input) {
        String reason = input.reason() == null ? "" : input.reason().strip();
        if (reason.isEmpty() || reason.length() > 300 || input.groupId() == null) {
            throw new BiException(ErrorCode.INVALID_REQUEST, "请选择部门并填写 1–300 字申请理由");
        }
        Integer days = input.days();
        if (days != null) {
            PermissionService.checkDays(days);
        }
        String tenant = scope.tenant();
        String user = scope.userId();
        jdbc.sql("SELECT id FROM perm_group WHERE tenant=? AND id=? FOR UPDATE")
                .params(tenant, input.groupId())
                .query(String.class)
                .optional()
                .orElseThrow(AccessRequests::conflict);
        UserGroup group =
                store.group(tenant, input.groupId()).orElseThrow(AccessRequests::conflict);
        boolean renewal = permissions.temporary(tenant, group.id(), user).isPresent();
        if (scope.groups().contains(group.id()) && !renewal
                || group.members().contains(user)
                || jdbc.sql(
                                        "SELECT COUNT(*) FROM perm_request WHERE tenant=? AND"
                                                + " applicant=? AND group_id=? AND state='PENDING'")
                                .params(tenant, user, group.id())
                                .query(Integer.class)
                                .single()
                        > 0) {
            throw conflict();
        }
        jdbc.sql(
                        "INSERT INTO"
                            + " perm_request(tenant,id,group_id,group_name,group_version,applicant,reason,days,renewal,state,created_at)"
                            + " VALUES(?,?,?,?,?,?,?,?,?,'PENDING',CURRENT_TIMESTAMP)")
                .params(
                        tenant,
                        UUID.randomUUID().toString(),
                        group.id(),
                        group.name(),
                        group.version(),
                        user,
                        reason,
                        days,
                        renewal)
                .update();
    }

    @Transactional
    public void decide(Scope scope, String id, boolean approve) {
        lockGroups(scope);
        String tenant = scope.tenant();
        var req =
                jdbc.sql(
                                "SELECT applicant,group_id,group_version,days FROM perm_request"
                                        + " WHERE tenant=? AND id=? AND state='PENDING' FOR UPDATE")
                        .params(tenant, id)
                        .query((rs, n) ->
                                new Pending(
                                        rs.getString(1),
                                        rs.getString(2),
                                        rs.getLong(3),
                                        rs.getObject(4, Integer.class)))
                        .optional()
                        .orElseThrow(AccessRequests::conflict);
        if (scope.userId().equals(req.user())) {
            throw new BiException(ErrorCode.PERMISSION_DENIED, "不能审批自己的申请");
        }
        if (approve) {
            var group = store.group(tenant, req.group()).orElseThrow(AccessRequests::conflict);
            if (group.version() != req.version()) {
                throw new BiException(ErrorCode.CONFLICT, "部门已变更，请驳回后重新申请");
            }
            Integer days = req.days();
            if (days != null) {
                permissions.grantTemporary(scope, group.id(), req.user(), days);
            } else {
                join(scope, group, req.user());
            }
        }
        jdbc.sql(
                        "UPDATE perm_request SET state=?,reviewer=?,decided_at=CURRENT_TIMESTAMP"
                                + " WHERE tenant=? AND id=?")
                .params(approve ? "APPROVED" : "REJECTED", scope.userId(), tenant, id)
                .update();
    }

    /** 长期加入。原有的临时记录不再需要，一并删除。 */
    private void join(Scope scope, UserGroup group, String user) {
        store.deleteMembership(scope.tenant(), group.id(), user);
        var members = new ArrayList<>(group.members());
        members.add(user);
        permissions.updateGroup(
                scope,
                group.id(),
                group.version(),
                new PermissionService.GroupInput(
                        group.name(),
                        group.description(),
                        members,
                        group.attrs(),
                        group.clearance(),
                        group.parentId()));
    }

    private record Pending(String user, String group, long version, @Nullable Integer days) {}

    private static BiException conflict() {
        return new BiException(ErrorCode.CONFLICT, "申请已处理、已加入部门或部门不存在");
    }
}
