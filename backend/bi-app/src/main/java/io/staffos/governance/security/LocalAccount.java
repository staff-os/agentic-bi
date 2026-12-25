package io.staffos.governance.security;

import io.staffos.common.Scope;
import java.time.Instant;
import org.jspecify.annotations.Nullable;

/**
 * A locally managed user account authenticated by username and password.
 *
 * @param scope user identity, tenant, workspace, roles, row attributes and clearance
 * @param passwordHash BCrypt-encoded password hash
 * @param displayName human-readable name shown in the UI
 * @param email optional email address
 * @param enabled whether the account may sign in
 * @param mustChangePassword whether the password is temporary: the account can do nothing but
 *     change it
 * @param sessionVersion version of the sessions that still count; raising it ends all others
 * @param lastLoginAt last password sign-in, if any
 */
public record LocalAccount(
        Scope scope,
        String passwordHash,
        String displayName,
        @Nullable String email,
        boolean enabled,
        boolean mustChangePassword,
        long sessionVersion,
        @Nullable Instant lastLoginAt) {

    /** A new account that has never signed in. */
    public LocalAccount(
            Scope scope,
            String passwordHash,
            String displayName,
            @Nullable String email,
            boolean enabled,
            boolean mustChangePassword) {
        this(scope, passwordHash, displayName, email, enabled, mustChangePassword, 0, null);
    }

    public String username() {
        return scope.userId();
    }

    /** The account with a new password; every earlier session ends. */
    public LocalAccount withPassword(String hash, boolean temporary) {
        return new LocalAccount(
                scope,
                hash,
                displayName,
                email,
                enabled,
                temporary,
                sessionVersion + 1,
                lastLoginAt);
    }

    /** The account enabled or disabled; every earlier session ends. */
    public LocalAccount withEnabled(boolean value) {
        return new LocalAccount(
                scope,
                passwordHash,
                displayName,
                email,
                value,
                mustChangePassword,
                sessionVersion + 1,
                lastLoginAt);
    }

    /** The account with another name, address, roles or clearance; sessions go on with them. */
    public LocalAccount withProfile(Scope newScope, String name, @Nullable String address) {
        return new LocalAccount(
                newScope,
                passwordHash,
                name,
                address,
                enabled,
                mustChangePassword,
                sessionVersion,
                lastLoginAt);
    }
}
