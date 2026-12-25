package io.staffos.permission;

import io.staffos.common.Scope;
import io.staffos.common.ScopeResolver;
import io.staffos.common.directory.ExternalGroups;
import io.staffos.query.acl.DatasetPolicies;
import io.staffos.query.acl.DatasetPolicy;
import io.staffos.query.acl.ExportAccess;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.jspecify.annotations.Nullable;

/**
 * The tenant's permissions as the rest of the platform reads them: the effective scope of a user
 * (identity plus grants) and each dataset's policy. Each tenant's data is held in memory and
 * reloaded when its revision changes; the revision is checked at most once per {@code recheck}, so
 * a change made on another instance applies within that delay.
 */
public final class PermissionDirectory implements ScopeResolver, DatasetPolicies, ExternalGroups {

    /** The highest clearance level. */
    public static final int MAX_CLEARANCE = 3;

    private final PermissionStore store;
    private final Clock clock;
    private final Duration recheck;
    private final Map<String, Snapshot> cache = new ConcurrentHashMap<>();

    /**
     * One tenant's permissions at one revision.
     *
     * @param revision the revision they were loaded at
     * @param checked when the revision was last compared with the store
     * @param groups groups by name
     * @param timed 有期限的成员，使用前须按当前时间判断
     * @param external 每个用户所在的企业用户组
     * @param grants personal grants by user id
     * @param policies dataset policies by dataset key
     * @param exports 导出限制
     */
    record Snapshot(
            long revision,
            Instant checked,
            List<UserGroup> groups,
            List<TimedMembership> timed,
            Map<String, Set<String>> external,
            Map<String, UserGrant> grants,
            Map<String, PolicyRecord> policies,
            ExportAccess exports) {

        /** 用户此刻所在的组，临时成员只在有效期内计入。 */
        List<UserGroup> groupsOf(String user, Instant now) {
            var direct = new LinkedHashSet<String>();
            groups.stream()
                    .filter(g -> g.members().contains(user))
                    .forEach(g -> direct.add(g.id()));
            timed.stream()
                    .filter(m -> m.userId().equals(user) && m.activeAt(now))
                    .forEach(m -> direct.add(m.groupId()));
            direct.addAll(synced(user));
            return withAncestors(groups, direct);
        }

        /** 由企业用户组带来的本地用户组。 */
        List<String> synced(String user) {
            return mapped(groups, external.getOrDefault(user, Set.of()));
        }
    }

    public PermissionDirectory(PermissionStore store, Clock clock, Duration recheck) {
        this.store = store;
        this.clock = clock;
        this.recheck = recheck;
    }

    /** Forgets what is cached for a tenant, after a change made here. */
    public void invalidate(String tenant) {
        cache.remove(tenant);
    }

    Snapshot snapshot(String tenant) {
        Instant now = clock.instant();
        Snapshot s = cache.get(tenant);
        if (s != null && now.isBefore(s.checked().plus(recheck))) {
            return s;
        }
        long revision = store.revision(tenant);
        Snapshot fresh;
        if (s != null && s.revision() == revision) {
            fresh =
                    new Snapshot(
                            revision,
                            now,
                            s.groups(),
                            s.timed(),
                            s.external(),
                            s.grants(),
                            s.policies(),
                            s.exports());
        } else {
            Map<String, UserGrant> grants = new LinkedHashMap<>();
            store.grants(tenant).forEach(g -> grants.put(g.userId(), g));
            Map<String, PolicyRecord> policies = new LinkedHashMap<>();
            store.policies(tenant).forEach(p -> policies.put(p.dataset(), p));
            fresh =
                    new Snapshot(
                            revision,
                            now,
                            store.groups(tenant),
                            store.memberships(tenant, now),
                            store.external(tenant),
                            grants,
                            policies,
                            exports(store.export(tenant).orElse(ExportSetting.NONE), policies));
        }
        cache.put(tenant, fresh);
        return fresh;
    }

    private static List<String> mapped(List<UserGroup> groups, Set<String> names) {
        return groups.stream()
                .filter(g -> g.externalGroups().stream().anyMatch(names::contains))
                .map(UserGroup::id)
                .toList();
    }

    /** 只有对应的本地用户组变化时才推进权限版本，避免每次登录都让全租户的缓存失效。 */
    @Override
    public void record(String tenant, String userId, Collection<String> names) {
        Set<String> before = store.external(tenant).getOrDefault(userId, Set.of());
        Set<String> after = new LinkedHashSet<>(names);
        if (before.equals(after)) {
            return;
        }
        store.saveExternal(tenant, userId, after, clock.instant());
        List<UserGroup> groups = store.groups(tenant);
        if (!mapped(groups, before).equals(mapped(groups, after))) {
            store.bump(tenant);
        }
        invalidate(tenant);
    }

    /** 祖先节点也参与规则匹配，多个路径命中同一组时只合并一次。 */
    private static List<UserGroup> withAncestors(List<UserGroup> groups, Set<String> direct) {
        var byId = new LinkedHashMap<String, UserGroup>();
        groups.forEach(g -> byId.put(g.id(), g));
        var included = new LinkedHashSet<String>();
        for (var group : groups) {
            if (!direct.contains(group.id())) {
                continue;
            }
            UserGroup current = group;
            while (current != null && included.add(current.id())) {
                current = byId.get(current.parentId());
            }
        }
        return groups.stream().filter(g -> included.contains(g.id())).toList();
    }

    private static ExportAccess exports(ExportSetting setting, Map<String, PolicyRecord> policies) {
        Map<String, Integer> levels = new LinkedHashMap<>();
        policies.forEach((dataset, p) -> {
            Integer level = p.policy().exportLevel();
            if (level != null) {
                levels.put(dataset, level);
            }
        });
        return new ExportAccess(setting.restricted(), setting.allowed(), levels);
    }

    @Override
    public ExportAccess exports(String tenant) {
        return snapshot(tenant).exports();
    }

    @Override
    public Scope resolve(Scope identity) {
        Snapshot s = snapshot(identity.tenant());
        List<UserGroup> groups = s.groupsOf(identity.userId(), clock.instant());
        return effective(identity, groups, s.grants().get(identity.userId()));
    }

    /**
     * The identity with what its groups and its personal grant add: attribute values united, the
     * highest clearance, the groups recorded.
     *
     * @param identity identity from the token or the directory
     * @param groups the groups the user is in
     * @param grant the personal grant, if any
     * @return the effective scope
     */
    public static Scope effective(
            Scope identity, List<UserGroup> groups, @Nullable UserGrant grant) {
        Map<String, Set<String>> attrs = new LinkedHashMap<>();
        identity.attributes()
                .forEach((k, v) -> attrs.computeIfAbsent(k, x -> new LinkedHashSet<>()).addAll(v));
        int clearance = identity.clearance();
        Set<String> ids = new LinkedHashSet<>(identity.groups());
        for (UserGroup g : groups) {
            ids.add(g.id());
            g.attrs()
                    .forEach((k, v) ->
                            attrs.computeIfAbsent(k, x -> new LinkedHashSet<>()).addAll(v));
            Integer c = g.clearance();
            if (c != null) {
                clearance = Math.max(clearance, c);
            }
        }
        if (grant != null) {
            grant.attrs()
                    .forEach((k, v) ->
                            attrs.computeIfAbsent(k, x -> new LinkedHashSet<>()).addAll(v));
            Integer c = grant.clearance();
            if (c != null) {
                clearance = Math.max(clearance, c);
            }
        }
        if (ids.isEmpty() && grant == null && groups.isEmpty()) {
            return identity;
        }
        Map<String, List<String>> merged = new LinkedHashMap<>();
        attrs.forEach((k, v) -> merged.put(k, new ArrayList<>(v)));
        return new Scope(
                identity.tenant(),
                identity.workspace(),
                identity.userId(),
                identity.roles(),
                merged,
                Math.min(MAX_CLEARANCE, clearance),
                ids);
    }

    @Override
    public Optional<DatasetPolicy> find(String tenant, String dataset) {
        return Optional.ofNullable(snapshot(tenant).policies().get(dataset))
                .map(PolicyRecord::policy);
    }

    @Override
    public long revision(String tenant) {
        return snapshot(tenant).revision();
    }
}
