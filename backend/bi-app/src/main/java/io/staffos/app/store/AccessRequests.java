package io.staffos.app.store;

import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.common.Scope;
import io.staffos.permission.PermissionService;
import io.staffos.permission.PermissionStore;
import io.staffos.permission.UserGroup;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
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

  public record Option(String id, String name) {}

  public record Request(
      String id,
      String groupId,
      String groupName,
      long version,
      String applicant,
      String reason,
      String state,
      String reviewer,
      Instant createdAt) {}

  public record Submission(String groupId, String reason) {}

  public List<Option> options(Scope scope) {
    return store.groups(scope.tenant()).stream()
        .filter(g -> !scope.groups().contains(g.id()) && !g.members().contains(scope.userId()))
        .map(g -> new Option(g.id(), g.name()))
        .toList();
  }

  public List<Request> list(Scope scope, boolean review) {
    if (review) {
      PermissionService.requireAdmin(scope);
    }
    return jdbc.sql(
            "SELECT * FROM perm_request WHERE tenant=? AND (applicant=? OR ?=1) ORDER BY CASE WHEN state='PENDING' THEN 0 ELSE 1 END,created_at DESC LIMIT 200")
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
                rs.getTimestamp("created_at").toInstant()))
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
    String tenant = scope.tenant();
    String user = scope.userId();
    jdbc.sql("SELECT id FROM perm_group WHERE tenant=? AND id=? FOR UPDATE")
        .params(tenant, input.groupId())
        .query(String.class)
        .optional()
        .orElseThrow(AccessRequests::conflict);
    UserGroup group = store.group(tenant, input.groupId()).orElseThrow(AccessRequests::conflict);
    if (scope.groups().contains(group.id())
        || group.members().contains(user)
        || jdbc.sql(
                    "SELECT COUNT(*) FROM perm_request WHERE tenant=? AND applicant=? AND group_id=? AND state='PENDING'")
                .params(tenant, user, group.id())
                .query(Integer.class)
                .single()
            > 0) {
      throw conflict();
    }
    jdbc.sql(
            "INSERT INTO perm_request(tenant,id,group_id,group_name,group_version,applicant,reason,state,created_at) VALUES(?,?,?,?,?,?,?,'PENDING',CURRENT_TIMESTAMP)")
        .params(
            tenant,
            UUID.randomUUID().toString(),
            group.id(),
            group.name(),
            group.version(),
            user,
            reason)
        .update();
  }

  @Transactional
  public void decide(Scope scope, String id, boolean approve) {
    lockGroups(scope);
    String tenant = scope.tenant();
    var req =
        jdbc.sql(
                "SELECT applicant,group_id,group_version FROM perm_request WHERE tenant=? AND id=? AND state='PENDING' FOR UPDATE")
            .params(tenant, id)
            .query((rs, n) -> new Pending(rs.getString(1), rs.getString(2), rs.getLong(3)))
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
      var members = new ArrayList<>(group.members());
      members.add(req.user());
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
    jdbc.sql(
            "UPDATE perm_request SET state=?,reviewer=?,decided_at=CURRENT_TIMESTAMP WHERE tenant=? AND id=?")
        .params(approve ? "APPROVED" : "REJECTED", scope.userId(), tenant, id)
        .update();
  }

  private record Pending(String user, String group, long version) {}

  private static BiException conflict() {
    return new BiException(ErrorCode.CONFLICT, "申请已处理、已加入部门或部门不存在");
  }
}
