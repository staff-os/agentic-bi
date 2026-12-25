package io.staffos.app.web;

import io.staffos.common.Scope;
import io.staffos.datasource.TablePreview;
import io.staffos.governance.audit.Audited;
import io.staffos.governance.security.CurrentScope;
import io.staffos.permission.ExportSetting;
import io.staffos.permission.PermissionPreview;
import io.staffos.permission.PermissionPreview.PermissionExplanation;
import io.staffos.permission.PermissionPreview.PreviewRequest;
import io.staffos.permission.PermissionService;
import io.staffos.permission.PermissionService.DatasetPermissionSummary;
import io.staffos.permission.PermissionService.DatasetPermissions;
import io.staffos.permission.PermissionService.GrantInput;
import io.staffos.permission.PermissionService.GroupInput;
import io.staffos.permission.PermissionService.PermissionUser;
import io.staffos.permission.PolicyRecord;
import io.staffos.permission.UserGroup;
import io.staffos.query.acl.DatasetPolicy;
import io.staffos.query.acl.ExportGuard;
import io.staffos.query.result.QueryResult;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * Data permissions, for platform administrators: dataset row rules and masked columns, user groups,
 * personal grants, and what a given user sees.
 */
@RestController
@RequestMapping("/api/v1/permissions")
public class PermissionController {
    private final io.staffos.app.store.AccessRequests requests;
    private final PermissionService service;
    private final PermissionPreview preview;
    private final ExportGuard exports;

    public PermissionController(
            PermissionService service,
            PermissionPreview preview,
            io.staffos.app.store.AccessRequests requests,
            ExportGuard exports) {
        this.exports = exports;
        this.requests = requests;
        this.service = service;
        this.preview = preview;
    }

    /**
     * What the caller may do.
     *
     * @param canManage the caller may manage data permissions
     * @param canTrace 允许查看资产血缘
     * @param canExport 可以导出数据，具体字段还受数据集的可导出密级限制
     */
    public record PermissionCapabilities(boolean canManage, boolean canExport, boolean canTrace) {}

    /**
     * 提交的导出权限。
     *
     * @param restricted 只允许指定的人导出
     * @param allowed 可以导出的用户和用户组
     */
    public record ExportInput(boolean restricted, DatasetPolicy.@Nullable Targets allowed) {}

    @GetMapping("/capabilities")
    public PermissionCapabilities permissionCapabilities() {
        Scope scope = CurrentScope.get();
        return new PermissionCapabilities(
                scope.isAdmin(),
                exports.allowed(scope),
                scope.isAdmin() || scope.hasRole(Scope.DATA_STEWARD));
    }

    @GetMapping("/datasets")
    public List<DatasetPermissionSummary> listDatasetPermissions() {
        return service.datasets(CurrentScope.get());
    }

    @GetMapping("/datasets/{key}")
    public DatasetPermissions getDatasetPermissions(@PathVariable String key) {
        return service.dataset(CurrentScope.get(), key);
    }

    @PutMapping("/datasets/{key}")
    @Audited("permission.dataset.update")
    public PolicyRecord saveDatasetPermissions(
            @PathVariable String key,
            @RequestParam long version,
            @RequestBody DatasetPolicy policy) {
        return service.savePolicy(CurrentScope.get(), key, version, policy);
    }

    @GetMapping("/export")
    public ExportSetting getExportAccess() {
        return service.export(CurrentScope.get());
    }

    @PutMapping("/export")
    @Audited("permission.export.update")
    public ExportSetting saveExportAccess(
            @RequestParam long version, @RequestBody ExportInput input) {
        return service.saveExport(CurrentScope.get(), version, input.restricted(), input.allowed());
    }

    @GetMapping("/groups")
    public List<UserGroup> listUserGroups() {
        return service.groups(CurrentScope.get());
    }

    @org.springframework.transaction.annotation.Transactional
    @PostMapping("/groups")
    @ResponseStatus(HttpStatus.CREATED)
    @Audited("permission.group.create")
    public UserGroup createUserGroup(@RequestBody GroupInput group) {
        requests.lockGroups(CurrentScope.get());
        return service.createGroup(CurrentScope.get(), group);
    }

    @org.springframework.transaction.annotation.Transactional
    @PutMapping("/groups/{id}")
    @Audited("permission.group.update")
    public UserGroup updateUserGroup(
            @PathVariable String id, @RequestParam long version, @RequestBody GroupInput group) {
        requests.lockGroups(CurrentScope.get());
        return service.updateGroup(CurrentScope.get(), id, version, group);
    }

    @org.springframework.transaction.annotation.Transactional
    @DeleteMapping("/groups/{id}")
    @Audited("permission.group.delete")
    public UserGroup deleteUserGroup(@PathVariable String id) {
        requests.lockGroups(CurrentScope.get());
        return service.deleteGroup(CurrentScope.get(), id);
    }

    /** 提前收回一个用户的临时权限。 */
    @DeleteMapping("/groups/{id}/temporary/{userId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Audited("permission.temporary.revoke")
    public void revokeTemporaryAccess(@PathVariable String id, @PathVariable String userId) {
        service.revokeTemporary(CurrentScope.get(), id, userId);
    }

    @GetMapping("/users")
    public List<PermissionUser> listPermissionUsers() {
        return service.users(CurrentScope.get());
    }

    @PutMapping("/users/{userId}/grant")
    @Audited("permission.grant.update")
    public PermissionUser saveUserGrant(
            @PathVariable String userId, @RequestBody GrantInput grant) {
        return service.saveGrant(CurrentScope.get(), userId, grant);
    }

    @GetMapping("/explain")
    @Audited("permission.preview")
    public PermissionExplanation explainPermissions(
            @RequestParam String user, @RequestParam String dataset) {
        return preview.explain(CurrentScope.get(), user, dataset);
    }

    @PostMapping("/preview/query")
    @Audited("permission.preview")
    public QueryResult previewQueryAs(@RequestBody PreviewRequest request) {
        return preview.query(CurrentScope.get(), request);
    }

    @PostMapping("/preview/rows")
    @Audited("permission.preview")
    public TablePreview previewRowsAs(@RequestBody PreviewRequest request) {
        return preview.rows(CurrentScope.get(), request);
    }
}
