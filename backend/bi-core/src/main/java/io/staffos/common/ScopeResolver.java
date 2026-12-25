package io.staffos.common;

/**
 * Turns the identity a token carries into the scope a request runs with, by adding what the
 * platform grants on top (user groups, attribute values, clearance). Background jobs that run for a
 * user apply it to the identity recorded for that user, so grants changed since apply at once.
 */
@FunctionalInterface
public interface ScopeResolver {

    /** Leaves the identity as it is. */
    ScopeResolver IDENTITY = identity -> identity;

    /**
     * The effective scope.
     *
     * @param identity the identity from the token or the user directory
     * @return the identity with the platform's grants added
     */
    Scope resolve(Scope identity);
}
