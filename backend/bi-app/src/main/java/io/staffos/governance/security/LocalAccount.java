package io.staffos.governance.security;

import io.staffos.common.Scope;
import org.jspecify.annotations.Nullable;

/**
 * A locally managed user account authenticated by username and password.
 *
 * @param scope user identity, tenant, workspace, roles, row attributes and clearance
 * @param passwordHash BCrypt-encoded password hash
 * @param displayName human-readable name shown in the UI
 * @param email optional email address
 * @param enabled whether the account may sign in
 */
public record LocalAccount(
    Scope scope,
    String passwordHash,
    String displayName,
    @Nullable String email,
    boolean enabled) {}
