package io.staffos.permission;

import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.common.Ids;
import io.staffos.common.Scope;
import io.staffos.common.directory.UserDirectory;
import io.staffos.common.directory.UserProfile;
import io.staffos.query.acl.DatasetPolicy;
import io.staffos.query.acl.DatasetPolicy.Targets;
import io.staffos.query.acl.PermissionEngine;
import io.staffos.semantic.model.Dataset;
import io.staffos.semantic.model.Dataset.DatasetField;
import io.staffos.semantic.model.Dimension;
import io.staffos.semantic.model.Domain;
import io.staffos.semantic.model.MetricCaliber;
import io.staffos.semantic.model.RowPolicy;
import io.staffos.semantic.model.SemanticModel;
import io.staffos.semantic.service.SemanticRepository;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;

/** Administration of data permissions: groups, personal grants and dataset policies. */
public final class PermissionService {

    private final PermissionStore store;
    private final PermissionDirectory directory;
    private final SemanticRepository semantics;
    private final UserDirectory users;
    private final Clock clock;

    public PermissionService(
            PermissionStore store,
            PermissionDirectory directory,
            SemanticRepository semantics,
            UserDirectory users,
            Clock clock) {
        this.store = store;
        this.directory = directory;
        this.semantics = semantics;
        this.users = users;
        this.clock = clock;
    }

    /** Only administrators manage data permissions. */
    public static void requireAdmin(Scope s) {
        if (!s.isAdmin()) {
            throw new BiException(ErrorCode.PERMISSION_DENIED, "只有平台管理员可以管理数据权限");
        }
    }

    // ---------------------------------------------------------------- datasets

    /**
     * A dataset in the list.
     *
     * @param key dataset key
     * @param name dataset name
     * @param domain domain name
     * @param rowsEnabled whether its row rules apply
     * @param rules number of row rules
     * @param masked number of masked fields
     * @param updatedBy last editor of its permissions, if any
     * @param updatedAt last edit, if any
     */
    public record DatasetPermissionSummary(
            String key,
            String name,
            String domain,
            boolean rowsEnabled,
            int rules,
            int masked,
            @Nullable String updatedBy,
            @Nullable Instant updatedAt) {}

    /** The datasets of the semantic model with a summary of their permissions. */
    public List<DatasetPermissionSummary> datasets(Scope s) {
        requireAdmin(s);
        SemanticModel m = semantics.current(s);
        PermissionDirectory.Snapshot snap = directory.snapshot(s.tenant());
        List<DatasetPermissionSummary> out = new ArrayList<>();
        for (Dataset ds : m.datasets()) {
            PolicyRecord p = snap.policies().get(ds.key());
            DatasetPolicy policy = p == null ? DatasetPolicy.OPEN : p.policy();
            out.add(
                    new DatasetPermissionSummary(
                            ds.key(),
                            ds.name(),
                            m.domain(ds.domain()).map(Domain::name).orElse(ds.domain()),
                            policy.rowsEnabled(),
                            policy.rules().size(),
                            policy.columns().size(),
                            p == null ? null : p.updatedBy(),
                            p == null ? null : p.updatedAt()));
        }
        out.sort(Comparator.comparing(DatasetPermissionSummary::name));
        return out;
    }

    /**
     * A field as the settings page shows it.
     *
     * @param key field key
     * @param label display label
     * @param semanticType measure, dimension, time or identifier
     * @param dataType SQL type
     * @param sensitivity sensitivity level
     * @param filterable whether row conditions may use it
     * @param maskable whether it can be shown masked
     * @param values known values, for suggestions
     */
    public record PermissionField(
            String key,
            String label,
            String semanticType,
            String dataType,
            int sensitivity,
            boolean filterable,
            boolean maskable,
            List<String> values) {}

    /**
     * A global row policy of the semantic model as it applies to one dataset.
     *
     * @param dimension dimension key
     * @param label dimension name
     * @param attribute user attribute it compares with
     * @param field the dataset field it filters, or null when the dataset does not have the dimension
     */
    public record GlobalPolicyView(
            String dimension, String label, String attribute, @Nullable String field) {}

    /**
     * A metric computed on the dataset, for the preview.
     *
     * @param key metric key
     * @param name metric name
     */
    public record MetricOption(String key, String name) {}

    /**
     * The permission settings of one dataset.
     *
     * @param key dataset key
     * @param name dataset name
     * @param domain domain name
     * @param fields its fields
     * @param global the model's global row policies
     * @param policy the dataset's own permissions
     * @param version version to send back when saving
     * @param updatedBy last editor, if any
     * @param updatedAt last edit, if any
     * @param metrics metrics computed on it
     * @param attributes attribute names known in the tenant
     */
    public record DatasetPermissions(
            String key,
            String name,
            String domain,
            List<PermissionField> fields,
            List<GlobalPolicyView> global,
            DatasetPolicy policy,
            long version,
            @Nullable String updatedBy,
            @Nullable Instant updatedAt,
            List<MetricOption> metrics,
            List<String> attributes) {}

    public DatasetPermissions dataset(Scope s, String key) {
        requireAdmin(s);
        SemanticModel m = semantics.current(s);
        Dataset ds = dataset(m, key);
        PolicyRecord p = directory.snapshot(s.tenant()).policies().get(key);
        List<PermissionField> fields = new ArrayList<>();
        for (DatasetField f : ds.fields()) {
            Optional<Dimension> dim = dimension(m, f);
            fields.add(
                    new PermissionField(
                            f.key(),
                            label(m, f),
                            f.semanticType().name().toLowerCase(java.util.Locale.ROOT),
                            f.dataType(),
                            f.sensitivity(),
                            PermissionRules.filterable(f),
                            PermissionEngine.maskable(f),
                            dim.map(d ->
                                            d.values().stream()
                                                    .map(Dimension.DimensionValue::value)
                                                    .toList())
                                    .orElse(List.of())));
        }
        List<GlobalPolicyView> global = new ArrayList<>();
        for (RowPolicy rp : m.rowPolicies()) {
            global.add(
                    new GlobalPolicyView(
                            rp.dimension(),
                            m.dimension(rp.dimension()).map(Dimension::name).orElse(rp.dimension()),
                            rp.attribute(),
                            ds.fieldForDimension(rp.dimension())
                                    .map(DatasetField::key)
                                    .orElse(null)));
        }
        List<MetricOption> metrics = new ArrayList<>();
        m.metrics()
                .forEach(mt -> {
                    String caliber = mt.defaultCaliber();
                    if (caliber != null
                            && m.caliber(caliber)
                                    .map(MetricCaliber::dataset)
                                    .filter(key::equals)
                                    .isPresent()) {
                        metrics.add(new MetricOption(mt.key(), mt.name()));
                    }
                });
        return new DatasetPermissions(
                ds.key(),
                ds.name(),
                m.domain(ds.domain()).map(Domain::name).orElse(ds.domain()),
                fields,
                global,
                p == null ? DatasetPolicy.OPEN : p.policy(),
                p == null ? 0 : p.version(),
                p == null ? null : p.updatedBy(),
                p == null ? null : p.updatedAt(),
                metrics,
                attributes(s.tenant()));
    }

    /** Saves a dataset's permissions; they apply at once. */
    public PolicyRecord savePolicy(Scope s, String key, long version, @Nullable DatasetPolicy in) {
        requireAdmin(s);
        Dataset ds = dataset(semantics.current(s), key);
        DatasetPolicy policy =
                PermissionRules.policy(in, ds, knownUsers(s.tenant()), groupIds(s.tenant()));
        PolicyRecord record =
                new PolicyRecord(s.tenant(), key, policy, version + 1, s.userId(), clock.instant());
        if (!store.savePolicy(record, version)) {
            throw conflict();
        }
        changed(s.tenant());
        return record;
    }

    // ---------------------------------------------------------------- export

    /** 谁可以导出数据。 */
    public ExportSetting export(Scope s) {
        requireAdmin(s);
        return store.export(s.tenant()).orElse(ExportSetting.NONE);
    }

    /** 保存导出权限，立即生效。 */
    public ExportSetting saveExport(
            Scope s, long version, boolean restricted, @Nullable Targets allowed) {
        requireAdmin(s);
        Targets checked =
                PermissionRules.targets(
                        allowed, knownUsers(s.tenant()), groupIds(s.tenant()), "allowed");
        var saved =
                new ExportSetting(restricted, checked, version + 1, s.userId(), clock.instant());
        if (!store.saveExport(s.tenant(), saved, version)) {
            throw conflict();
        }
        changed(s.tenant());
        return saved;
    }

    // ---------------------------------------------------------------- groups

    /**
     * A group, as submitted.
     *
     * @param name display name
     * @param description what it is for
     * @param members user ids
     * @param attrs attribute values granted
     * @param clearance clearance granted, or null for none
     * @param externalGroups 对应的企业用户组，修改时为空表示不变
     */
    public record GroupInput(
            @Nullable String name,
            @Nullable String description,
            @Nullable List<String> members,
            @Nullable Map<String, List<String>> attrs,
            @Nullable Integer clearance,
            @Nullable String parentId,
            @Nullable List<String> externalGroups) {
        public GroupInput(
                String name,
                String description,
                List<String> members,
                Map<String, List<String>> attrs,
                Integer clearance,
                String parentId) {
            this(name, description, members, attrs, clearance, parentId, null);
        }

        public GroupInput(
                String name,
                String description,
                List<String> members,
                Map<String, List<String>> attrs,
                Integer clearance) {
            this(name, description, members, attrs, clearance, null, null);
        }
    }

    public List<UserGroup> groups(Scope s) {
        requireAdmin(s);
        return directory.snapshot(s.tenant()).groups();
    }

    public UserGroup createGroup(Scope s, GroupInput in) {
        requireAdmin(s);
        List<UserGroup> existing = store.groups(s.tenant());
        if (existing.size() >= PermissionRules.MAX_GROUPS) {
            throw PermissionRules.invalid("name", "每个租户最多 " + PermissionRules.MAX_GROUPS + " 个用户组");
        }
        UserGroup g = group(s, Ids.newId("g"), in, 1, existing);
        store.insertGroup(g);
        changed(s.tenant());
        return g;
    }

    public UserGroup updateGroup(Scope s, String id, long version, GroupInput in) {
        requireAdmin(s);
        findGroup(s.tenant(), id);
        UserGroup g = group(s, id, in, version + 1, store.groups(s.tenant()));
        if (!store.updateGroup(g, version)) {
            throw conflict();
        }
        changed(s.tenant());
        return g;
    }

    /** Deletes a group no dataset permission refers to. */
    public UserGroup deleteGroup(Scope s, String id) {
        requireAdmin(s);
        UserGroup g = findGroup(s.tenant(), id);
        if (store.groups(s.tenant()).stream().anyMatch(x -> id.equals(x.parentId()))) {
            throw PermissionRules.invalid("parentId", "请先移走下级部门");
        }
        List<String> uses = new ArrayList<>();
        SemanticModel m = semantics.current(s);
        for (PolicyRecord p : store.policies(s.tenant())) {
            String ds = m.dataset(p.dataset()).map(Dataset::name).orElse(p.dataset());
            if (p.policy().exempt().groups().contains(id)) {
                uses.add(ds + " 的白名单");
            }
            p.policy().rules().stream()
                    .filter(r -> r.targets().groups().contains(id))
                    .forEach(r -> uses.add(ds + " 的规则「" + r.name() + "」"));
        }
        if (store.export(s.tenant()).orElse(ExportSetting.NONE).allowed().groups().contains(id)) {
            uses.add("导出权限");
        }
        if (!uses.isEmpty()) {
            throw new BiException(
                    ErrorCode.CONFLICT,
                    "用户组「" + g.name() + "」正被使用，先从这些地方移除：" + String.join("、", uses),
                    Map.of("uses", uses));
        }
        store.deleteGroup(s.tenant(), id);
        changed(s.tenant());
        return g;
    }

    private UserGroup group(Scope s, String id, GroupInput in, long version, List<UserGroup> all) {
        String name = PermissionRules.name(in.name(), "name", "用户组名称");
        if (all.stream().anyMatch(g -> !g.id().equals(id) && g.name().equals(name))) {
            throw PermissionRules.invalid("name", "已有同名用户组：" + name);
        }
        String asked = in.description();
        String description = asked == null ? "" : asked.strip();
        if (description.length() > PermissionRules.MAX_DESCRIPTION) {
            throw PermissionRules.invalid(
                    "description", "说明不能超过 " + PermissionRules.MAX_DESCRIPTION + " 个字符");
        }
        checkParent(all, id, in.parentId());
        List<String> external = in.externalGroups();
        List<String> kept =
                all.stream()
                        .filter(g -> g.id().equals(id))
                        .findFirst()
                        .map(UserGroup::externalGroups)
                        .orElse(List.of());
        return new UserGroup(
                s.tenant(),
                id,
                name,
                description,
                PermissionRules.users(
                        in.members(),
                        knownUsers(s.tenant()),
                        "members",
                        PermissionRules.MAX_MEMBERS),
                PermissionRules.attrs(in.attrs(), "attrs"),
                PermissionRules.clearance(in.clearance(), "clearance"),
                version,
                s.userId(),
                clock.instant(),
                in.parentId(),
                external == null ? kept : PermissionRules.external(external));
    }

    private static void checkParent(List<UserGroup> groups, String id, String parent) {
        var seen = new java.util.HashSet<String>();
        seen.add(id);
        String next = parent;
        while (next != null) {
            if (!seen.add(next)) {
                throw PermissionRules.invalid("parentId", "部门层级不能形成循环");
            }
            String key = next;
            next =
                    groups.stream()
                            .filter(g -> g.id().equals(key))
                            .findFirst()
                            .orElseThrow(() -> PermissionRules.invalid("parentId", "上级部门不存在"))
                            .parentId();
        }
    }

    private UserGroup findGroup(String tenant, String id) {
        return store.group(tenant, id)
                .orElseThrow(() -> new BiException(ErrorCode.NOT_FOUND, "用户组不存在"));
    }

    // ---------------------------------------------------------------- users

    /**
     * A user with where each permission comes from.
     *
     * @param userId user id
     * @param name display name
     * @param roles roles from the identity
     * @param identityAttrs attributes from the identity
     * @param identityClearance clearance from the identity
     * @param groups ids of the groups the user is in
     * @param grantAttrs attributes granted personally
     * @param grantClearance clearance granted personally, if any
     * @param attrs effective attributes
     * @param clearance effective clearance
     * @param seenAt last sign-in
     * @param temporary 尚未到期的临时用户组
     * @param synced 由企业用户组同步得到的用户组
     */
    public record PermissionUser(
            String userId,
            String name,
            List<String> roles,
            Map<String, List<String>> identityAttrs,
            int identityClearance,
            List<String> groups,
            Map<String, List<String>> grantAttrs,
            @Nullable Integer grantClearance,
            Map<String, List<String>> attrs,
            int clearance,
            Instant seenAt,
            List<TimedMembership> temporary,
            List<String> synced) {}

    /**
     * A personal grant, as submitted.
     *
     * @param attrs attribute values granted
     * @param clearance clearance granted, or null for none
     */
    public record GrantInput(
            @Nullable Map<String, List<String>> attrs, @Nullable Integer clearance) {}

    public List<PermissionUser> users(Scope s) {
        requireAdmin(s);
        PermissionDirectory.Snapshot snap = directory.snapshot(s.tenant());
        return users.list(s.tenant()).stream().map(p -> user(p, snap, clock.instant())).toList();
    }

    public PermissionUser user(Scope s, String userId) {
        requireAdmin(s);
        return user(profile(s.tenant(), userId), directory.snapshot(s.tenant()), clock.instant());
    }

    /** Sets a user's personal grant; an empty grant removes it. */
    public PermissionUser saveGrant(Scope s, String userId, GrantInput in) {
        requireAdmin(s);
        UserProfile p = profile(s.tenant(), userId);
        Map<String, List<String>> attrs = PermissionRules.attrs(in.attrs(), "attrs");
        Integer clearance = PermissionRules.clearance(in.clearance(), "clearance");
        if (attrs.isEmpty() && clearance == null) {
            store.deleteGrant(s.tenant(), userId);
        } else {
            store.saveGrant(
                    new UserGrant(
                            s.tenant(), userId, attrs, clearance, s.userId(), clock.instant()));
        }
        changed(s.tenant());
        return user(p, directory.snapshot(s.tenant()), clock.instant());
    }

    /** 尚未到期的临时成员记录。 */
    public Optional<TimedMembership> temporary(String tenant, String groupId, String userId) {
        return store.memberships(tenant, clock.instant()).stream()
                .filter(m -> m.groupId().equals(groupId) && m.userId().equals(userId))
                .findFirst();
    }

    /** 临时加入用户组。已有未到期的记录时在原到期时间上顺延，否则从现在开始计算。 */
    public TimedMembership grantTemporary(Scope s, String groupId, String userId, int days) {
        requireAdmin(s);
        findGroup(s.tenant(), groupId);
        checkDays(days);
        Instant now = clock.instant();
        var current = temporary(s.tenant(), groupId, userId);
        Instant from = current.map(TimedMembership::endsAt).orElse(now);
        Instant end = from.plus(Duration.ofDays(days));
        if (end.isAfter(now.plus(Duration.ofDays(PermissionRules.MAX_DAYS)))) {
            throw PermissionRules.invalid(
                    "days", "临时权限的到期时间最多到 " + PermissionRules.MAX_DAYS + " 天以后");
        }
        var m =
                new TimedMembership(
                        s.tenant(),
                        groupId,
                        userId,
                        current.map(TimedMembership::startsAt).orElse(now),
                        end,
                        s.userId());
        store.saveMembership(m);
        changed(s.tenant());
        return m;
    }

    /** 天数须为 1 到上限之间的整数。 */
    public static void checkDays(int days) {
        if (days < 1 || days > PermissionRules.MAX_DAYS) {
            throw PermissionRules.invalid("days", "期限须为 1 到 " + PermissionRules.MAX_DAYS + " 天");
        }
    }

    /** 提前收回临时权限，下一次请求起失效。 */
    public void revokeTemporary(Scope s, String groupId, String userId) {
        requireAdmin(s);
        if (!store.deleteMembership(s.tenant(), groupId, userId)) {
            throw new BiException(ErrorCode.NOT_FOUND, "临时权限不存在或已收回");
        }
        changed(s.tenant());
    }

    UserProfile profile(String tenant, String userId) {
        return users.find(tenant, userId)
                .orElseThrow(
                        () -> new BiException(ErrorCode.NOT_FOUND, "用户 " + userId + " 不存在或从未登录过"));
    }

    static PermissionUser user(UserProfile p, PermissionDirectory.Snapshot snap, Instant now) {
        Scope id = p.scope();
        List<UserGroup> groups = snap.groupsOf(id.userId(), now);
        UserGrant grant = snap.grants().get(id.userId());
        Scope eff = PermissionDirectory.effective(id, groups, grant);
        return new PermissionUser(
                id.userId(),
                p.name(),
                List.copyOf(new TreeSet<>(id.roles())),
                id.attributes(),
                id.clearance(),
                groups.stream().map(UserGroup::id).toList(),
                grant == null ? Map.of() : grant.attrs(),
                grant == null ? null : grant.clearance(),
                eff.attributes(),
                eff.clearance(),
                p.seenAt(),
                snap.timed().stream()
                        .filter(m -> m.userId().equals(id.userId()) && m.endsAt().isAfter(now))
                        .toList(),
                snap.synced(id.userId()));
    }

    // ---------------------------------------------------------------- helpers

    /** Attribute names used anywhere in the tenant: policies, identities, grants. */
    List<String> attributes(String tenant) {
        Set<String> out = new TreeSet<>();
        semantics.forTenant(tenant).rowPolicies().forEach(p -> out.add(p.attribute()));
        users.list(tenant).forEach(p -> out.addAll(p.scope().attributes().keySet()));
        PermissionDirectory.Snapshot snap = directory.snapshot(tenant);
        snap.groups().forEach(g -> out.addAll(g.attrs().keySet()));
        snap.grants().values().forEach(g -> out.addAll(g.attrs().keySet()));
        return List.copyOf(out);
    }

    private Set<String> knownUsers(String tenant) {
        return users.list(tenant).stream().map(UserProfile::userId).collect(Collectors.toSet());
    }

    private Set<String> groupIds(String tenant) {
        Set<String> out = new HashSet<>();
        store.groups(tenant).forEach(g -> out.add(g.id()));
        return out;
    }

    static Dataset dataset(SemanticModel m, String key) {
        return m.dataset(key)
                .orElseThrow(() -> new BiException(ErrorCode.NOT_FOUND, "数据集 " + key + " 不存在"));
    }

    static Optional<Dimension> dimension(SemanticModel m, DatasetField f) {
        String d = f.dimension();
        return d == null ? Optional.empty() : m.dimension(d);
    }

    static String label(SemanticModel m, DatasetField f) {
        return dimension(m, f).map(Dimension::name).orElseGet(() -> PermissionRules.label(f));
    }

    private void changed(String tenant) {
        store.bump(tenant);
        directory.invalidate(tenant);
    }

    private static BiException conflict() {
        return new BiException(ErrorCode.CONFLICT, "已被他人修改，请刷新后再试");
    }

    /** Group names by id, for messages. */
    Map<String, String> groupNames(String tenant) {
        Map<String, String> out = new LinkedHashMap<>();
        directory.snapshot(tenant).groups().forEach(g -> out.put(g.id(), g.name()));
        return out;
    }
}
