package io.staffos.governance.security;

import java.time.Instant;
import java.util.Optional;

/** Persistence contract for locally authenticated user accounts. */
public interface LocalAccountStore {

  /** Look up an account by tenant and username. */
  Optional<LocalAccount> findByUsername(String tenant, String username);

  /** Insert the account if no row exists for its tenant and username. */
  boolean saveIfAbsent(LocalAccount account, Instant now);

  /** Replace an existing account's password hash. */
  void updatePassword(String tenant, String username, String passwordHash, Instant now);

  /** Count local accounts under the given tenant. */
  long count(String tenant);
}
