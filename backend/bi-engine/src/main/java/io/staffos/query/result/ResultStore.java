package io.staffos.query.result;

import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.common.Hashing;
import io.staffos.common.Scope;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Keeps full results for download and for evidence, owned by the user who ran the query. Bounded
 * LRU in memory; a production deployment backs it with object storage.
 */
public final class ResultStore {
  /**
   * A stored result.
   *
   * @param owner user id
   * @param tenant tenant id
   * @param rows all rows
   * @param lineage provenance
   */
  public record Stored(
      String owner, String tenant, List<Map<String, Object>> rows, Lineage lineage) {}

  private final Map<String, Stored> entries;

  public ResultStore(int capacity) {
    this.entries = new io.staffos.common.LruMap<>(capacity);
  }

  public synchronized void put(String id, Stored stored) {
    entries.put(id, stored);
  }

  /**
   * Makes a cached result readable by a user it is served to: the owner keeps the id, anyone else
   * gets an entry of their own over the same rows. The id is the same on every call, so repeated
   * cache hits do not push other results out. Only for results whose cache key proves that the user
   * may see the same rows; it is not an access check.
   *
   * @param id id of the cached result
   * @param scope the user the result is served to
   * @return the id this user reads the rows under, or empty when the rows are no longer kept
   */
  public synchronized Optional<String> share(String id, Scope scope) {
    Stored s = entries.get(id);
    if (s == null || !s.tenant().equals(scope.tenant())) {
      return Optional.empty();
    }
    if (s.owner().equals(scope.userId())) {
      return Optional.of(id);
    }
    String own = "res_" + Hashing.shortSha256(id + "|" + scope.userId());
    entries.put(own, new Stored(scope.userId(), scope.tenant(), s.rows(), s.lineage()));
    return Optional.of(own);
  }

  /** Returns the stored result if the caller owns it (or is an admin of the same tenant). */
  public synchronized Stored get(String id, Scope scope) {
    Stored s = entries.get(id);
    if (s == null) {
      throw new BiException(ErrorCode.NOT_FOUND, "Result " + id + " is gone or never existed");
    }
    boolean owner = s.owner().equals(scope.userId()) && s.tenant().equals(scope.tenant());
    if (!owner && !(scope.isAdmin() && s.tenant().equals(scope.tenant()))) {
      throw new BiException(
          ErrorCode.PERMISSION_DENIED, "Result " + id + " belongs to another user");
    }
    return s;
  }
}
