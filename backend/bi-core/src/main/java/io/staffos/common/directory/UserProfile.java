package io.staffos.common.directory;

import io.staffos.common.Scope;
import java.time.Duration;
import java.time.Instant;
import org.jspecify.annotations.Nullable;

/**
 * What the platform last saw of a user: their permissions as the identity provider issued them at
 * sign-in, a display name and an optional e-mail address. Work done on a user's behalf while they
 * are away (subscriptions, alerts) uses this scope, never a wider one.
 *
 * @param scope tenant, roles, row attributes and clearance from the user's last sign-in
 * @param name display name
 * @param email e-mail address, when the identity provider supplies one
 * @param seenAt when the scope was recorded
 */
public record UserProfile(Scope scope, String name, @Nullable String email, Instant seenAt) {

    /** Profiles older than this no longer stand for the user's permissions. */
    public static final Duration MAX_AGE = Duration.ofDays(30);

    public String tenant() {
        return scope.tenant();
    }

    public String userId() {
        return scope.userId();
    }

    /** Whether the recorded permissions are too old to act on. */
    public boolean stale(Instant now) {
        return seenAt.plus(MAX_AGE).isBefore(now);
    }
}
