package io.staffos.permission;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/** Permissions in memory. */
final class MemoryPermissionStore implements PermissionStore {
    private final Map<String, UserGroup> groups = new ConcurrentHashMap<>();
    private final Map<String, UserGrant> grants = new ConcurrentHashMap<>();
    private final Map<String, PolicyRecord> policies = new ConcurrentHashMap<>();
    private final Map<String, TimedMembership> timed = new ConcurrentHashMap<>();
    private final Map<String, ExportSetting> exports = new ConcurrentHashMap<>();
    private final Map<String, Map<String, Set<String>>> external = new ConcurrentHashMap<>();
    private final Map<String, Long> revisions = new ConcurrentHashMap<>();
    int revisionReads;

    private static String key(String tenant, String id) {
        return tenant + "/" + id;
    }

    @Override
    public List<UserGroup> groups(String tenant) {
        return groups.values().stream()
                .filter(g -> g.tenant().equals(tenant))
                .sorted(Comparator.comparing(UserGroup::name))
                .toList();
    }

    @Override
    public Optional<UserGroup> group(String tenant, String id) {
        return Optional.ofNullable(groups.get(key(tenant, id)));
    }

    @Override
    public void insertGroup(UserGroup g) {
        groups.put(key(g.tenant(), g.id()), g);
    }

    @Override
    public synchronized boolean updateGroup(UserGroup g, long expected) {
        UserGroup old = groups.get(key(g.tenant(), g.id()));
        if (old == null || old.version() != expected) {
            return false;
        }
        groups.put(key(g.tenant(), g.id()), g);
        return true;
    }

    @Override
    public void deleteGroup(String tenant, String id) {
        groups.remove(key(tenant, id));
    }

    @Override
    public List<TimedMembership> memberships(String tenant, Instant now) {
        return timed.values().stream()
                .filter(m -> m.tenant().equals(tenant) && m.endsAt().isAfter(now))
                .toList();
    }

    @Override
    public void saveMembership(TimedMembership m) {
        timed.put(key(m.tenant(), m.groupId() + "/" + m.userId()), m);
    }

    @Override
    public boolean deleteMembership(String tenant, String groupId, String userId) {
        return timed.remove(key(tenant, groupId + "/" + userId)) != null;
    }

    @Override
    public Map<String, Set<String>> external(String tenant) {
        return Map.copyOf(external.getOrDefault(tenant, Map.of()));
    }

    @Override
    public void saveExternal(String tenant, String userId, Set<String> names, Instant at) {
        external.computeIfAbsent(tenant, t -> new ConcurrentHashMap<>()).put(userId, names);
    }

    @Override
    public List<UserGrant> grants(String tenant) {
        return new ArrayList<>(
                grants.values().stream().filter(g -> g.tenant().equals(tenant)).toList());
    }

    @Override
    public void saveGrant(UserGrant g) {
        grants.put(key(g.tenant(), g.userId()), g);
    }

    @Override
    public void deleteGrant(String tenant, String userId) {
        grants.remove(key(tenant, userId));
    }

    @Override
    public List<PolicyRecord> policies(String tenant) {
        return policies.values().stream().filter(p -> p.tenant().equals(tenant)).toList();
    }

    @Override
    public synchronized boolean savePolicy(PolicyRecord p, long expected) {
        PolicyRecord old = policies.get(key(p.tenant(), p.dataset()));
        long current = old == null ? 0 : old.version();
        if (current != expected) {
            return false;
        }
        policies.put(key(p.tenant(), p.dataset()), p);
        return true;
    }

    @Override
    public Optional<ExportSetting> export(String tenant) {
        return Optional.ofNullable(exports.get(tenant));
    }

    @Override
    public synchronized boolean saveExport(String tenant, ExportSetting setting, long expected) {
        if (export(tenant).orElse(ExportSetting.NONE).version() != expected) {
            return false;
        }
        exports.put(tenant, setting);
        return true;
    }

    @Override
    public long revision(String tenant) {
        revisionReads++;
        return revisions.getOrDefault(tenant, 0L);
    }

    @Override
    public void bump(String tenant) {
        revisions.merge(tenant, 1L, Long::sum);
    }
}
