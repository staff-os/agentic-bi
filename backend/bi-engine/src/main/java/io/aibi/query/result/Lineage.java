package io.aibi.query.result;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.aibi.query.time.ResolvedTime;
import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * Where a result came from. The evidence panel and the review agent use it to check numbers.
 *
 * @param queryFingerprint hash of the normalized query with resolved dates and calibers
 * @param sqlHash hash of SQL and parameters
 * @param calibers caliber ids used
 * @param datasets dataset keys used
 * @param resolvedTime absolute dates
 * @param dataAsOf data version token at execution time
 * @param aclFingerprint hash of the permissions in force
 * @param modelVersion semantic model version
 * @param unverified true for SQL-gateway results that bypassed the semantic layer
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record Lineage(
    String queryFingerprint,
    String sqlHash,
    List<String> calibers,
    List<String> datasets,
    @Nullable ResolvedTime resolvedTime,
    String dataAsOf,
    String aclFingerprint,
    long modelVersion,
    boolean unverified) {
  public Lineage {
    calibers = List.copyOf(calibers);
    datasets = List.copyOf(datasets);
  }
}
