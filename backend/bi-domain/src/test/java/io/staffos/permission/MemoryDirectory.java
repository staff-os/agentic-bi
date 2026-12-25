package io.staffos.permission;

import io.staffos.common.directory.UserDirectory;
import io.staffos.common.directory.UserProfile;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/** Users in memory. */
final class MemoryDirectory implements UserDirectory {
    private final Map<String, UserProfile> byKey = new ConcurrentHashMap<>();

    @Override
    public void record(UserProfile p) {
        byKey.put(p.tenant() + "/" + p.userId(), p);
    }

    @Override
    public Optional<UserProfile> find(String tenant, String userId) {
        return Optional.ofNullable(byKey.get(tenant + "/" + userId));
    }

    @Override
    public List<UserProfile> list(String tenant) {
        return byKey.values().stream()
                .filter(p -> p.tenant().equals(tenant))
                .sorted(Comparator.comparing(UserProfile::userId))
                .toList();
    }
}
