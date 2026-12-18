package io.staffos.review;

import java.util.List;
import java.util.Map;

/**
 * A table the analysis relied on.
 *
 * @param id evidence id cited by figures
 * @param title what the table shows
 * @param columns column names
 * @param rows rows keyed by column
 * @param unverified true when it came from exploratory SQL rather than the semantic layer
 * @param source query fingerprint or result id, for tracing
 */
public record Evidence(
    String id,
    String title,
    List<String> columns,
    List<Map<String, Object>> rows,
    boolean unverified,
    String source) {
  public Evidence {
    columns = io.staffos.common.Copies.list(columns);
    rows = io.staffos.common.Copies.list(rows);
  }
}
