package io.staffos.permission;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/** Where groups, grants and dataset permissions are kept. */
public interface PermissionStore {

    /** The tenant's groups, by name. */
    List<UserGroup> groups(String tenant);

    Optional<UserGroup> group(String tenant, String id);

    /** Inserts a group with version 1. */
    void insertGroup(UserGroup g);

    /**
     * Replaces a group if its stored version is {@code expected}; the new record carries {@code
     * expected + 1}.
     *
     * @return false when the stored version differs
     */
    boolean updateGroup(UserGroup g, long expected);

    void deleteGroup(String tenant, String id);

    /** 尚未到期的临时成员，包括还没开始的。 */
    List<TimedMembership> memberships(String tenant, Instant now);

    /** 新增或替换一个用户在一个组里的临时成员记录。 */
    void saveMembership(TimedMembership m);

    /** 删除临时成员记录，返回是否存在。 */
    boolean deleteMembership(String tenant, String groupId, String userId);

    /** 每个用户最近一次单点登录时所在的企业用户组。 */
    Map<String, Set<String>> external(String tenant);

    /** 替换一个用户的企业用户组。 */
    void saveExternal(String tenant, String userId, Set<String> names, Instant at);

    /** The tenant's personal grants. */
    List<UserGrant> grants(String tenant);

    /** Inserts or replaces a grant. */
    void saveGrant(UserGrant g);

    void deleteGrant(String tenant, String userId);

    /** The tenant's dataset permissions. */
    List<PolicyRecord> policies(String tenant);

    /**
     * Saves a dataset's permissions if the stored version is {@code expected} (0 when none is
     * stored); the new record carries {@code expected + 1}.
     *
     * @return false when the stored version differs
     */
    boolean savePolicy(PolicyRecord p, long expected);

    /** 租户的导出权限设置，没有时为空。 */
    Optional<ExportSetting> export(String tenant);

    /** 已保存的版本等于 {@code expected}（0 表示没有）时保存，否则返回 false。 */
    boolean saveExport(String tenant, ExportSetting setting, long expected);

    /** A number that grows with every change to the tenant's permissions. */
    long revision(String tenant);

    /** Increments the tenant's revision. */
    void bump(String tenant);
}
