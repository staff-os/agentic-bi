package io.staffos.dashboard;

import java.time.Instant;

/**
 * What one publish made visible. Like the dashboard itself it holds queries, never data.
 *
 * @param number the dashboard's publish count at the time, from 1
 * @param content the published content, exactly as it was
 * @param publishedBy publisher
 * @param publishedAt publish time
 */
public record DashboardVersion(
        int number, DashboardSpec content, String publishedBy, Instant publishedAt) {}
