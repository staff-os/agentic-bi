package io.aibi.query;

import java.time.Duration;

/**
 * Resource limits for queries, from the tenant's quota (QwenPaw resource governance defaults).
 *
 * @param defaultLimit rows when the query sets no limit
 * @param maxLimit largest allowed limit
 * @param previewRows rows shown to the model and in chat
 * @param timeout default statement timeout
 * @param maxTimeout largest timeout a query may ask for
 */
public record QueryLimits(
    int defaultLimit, int maxLimit, int previewRows, Duration timeout, Duration maxTimeout) {
  public static final QueryLimits DEFAULTS =
      new QueryLimits(1000, 10_000, 20, Duration.ofSeconds(30), Duration.ofSeconds(120));
}
