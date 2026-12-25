package io.staffos.governance.security;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

/** Persistence contract for locally authenticated user accounts. */
public interface LocalAccountStore {
    /** The tenant that built-in accounts belong to. */
    String TENANT = "t1";

    /** Look up an account by tenant and username. */
    Optional<LocalAccount> findByUsername(String tenant, String username);

    /** All accounts of a tenant, by username. */
    List<LocalAccount> list(String tenant);

    /** Like {@link #list}, holding the rows until the surrounding transaction ends. */
    List<LocalAccount> lock(String tenant);

    /** Insert the account if no row exists for its tenant and username. */
    boolean saveIfAbsent(LocalAccount account, Instant now);

    /** Replace everything about an existing account except its sign-in time. */
    void update(LocalAccount account, Instant now);

    /**
     * Replace the password if it is still the one that was checked.
     *
     * @return false when the account changed in the meantime
     */
    boolean changePassword(LocalAccount checked, String passwordHash, Instant now);

    /** Note a successful sign-in. */
    void recordLogin(String tenant, String username, Instant now);

    /** Count local accounts under the given tenant. */
    long count(String tenant);
}
