package io.staffos.permission;

import java.util.List;
import java.util.Optional;

/** Where groups, grants and dataset permissions are kept. */
public interface PermissionStore {

  /** The tenant's groups, by name. */
  List<UserGroup> groups(String tenant);

  Optional<UserGroup> group(String tenant, String id);

  /** Inserts a group with version 1. */
  void insertGroup(UserGroup g);

  /**
   * Replaces a group if its stored version is {@code expected}; the new record carries {@code
   * expected + 1}.
   *
   * @return false when the stored version differs
   */
  boolean updateGroup(UserGroup g, long expected);

  void deleteGroup(String tenant, String id);

  /** The tenant's personal grants. */
  List<UserGrant> grants(String tenant);

  /** Inserts or replaces a grant. */
  void saveGrant(UserGrant g);

  void deleteGrant(String tenant, String userId);

  /** The tenant's dataset permissions. */
  List<PolicyRecord> policies(String tenant);

  /**
   * Saves a dataset's permissions if the stored version is {@code expected} (0 when none is
   * stored); the new record carries {@code expected + 1}.
   *
   * @return false when the stored version differs
   */
  boolean savePolicy(PolicyRecord p, long expected);

  /** A number that grows with every change to the tenant's permissions. */
  long revision(String tenant);

  /** Increments the tenant's revision. */
  void bump(String tenant);
}
