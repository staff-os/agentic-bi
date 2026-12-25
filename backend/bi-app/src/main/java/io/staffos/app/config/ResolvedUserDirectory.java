package io.staffos.app.config;

import io.staffos.common.ScopeResolver;
import io.staffos.common.directory.UserDirectory;
import io.staffos.common.directory.UserProfile;
import java.util.List;
import java.util.Optional;

/**
 * The user directory as background work reads it: each recorded identity with the platform's
 * current grants added, so a grant changed after the user last signed in applies to the next run.
 */
final class ResolvedUserDirectory implements UserDirectory {

    /**
     * Hands the resolved directory to configuration that must not see it as a second {@link
     * UserDirectory} bean (the recorded one stays the only bean of that type).
     *
     * @param directory the recorded directory with grants applied
     */
    record Holder(UserDirectory directory) {}

    private final UserDirectory recorded;
    private final ScopeResolver grants;

    ResolvedUserDirectory(UserDirectory recorded, ScopeResolver grants) {
        this.recorded = recorded;
        this.grants = grants;
    }

    @Override
    public void record(UserProfile profile) {
        recorded.record(profile);
    }

    @Override
    public Optional<UserProfile> find(String tenant, String userId) {
        return recorded.find(tenant, userId).map(this::resolved);
    }

    @Override
    public List<UserProfile> list(String tenant) {
        return recorded.list(tenant).stream().map(this::resolved).toList();
    }

    private UserProfile resolved(UserProfile p) {
        return new UserProfile(grants.resolve(p.scope()), p.name(), p.email(), p.seenAt());
    }
}
