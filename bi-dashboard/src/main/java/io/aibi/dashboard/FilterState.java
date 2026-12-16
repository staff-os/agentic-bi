package io.aibi.dashboard;

import io.aibi.common.Copies;
import io.aibi.query.protocol.TimeSpec.TimeRange;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * The filters a viewer has set when a widget asks for data. Only the values travel; the query stays
 * on the server.
 *
 * @param time time filter value, or null for the widget's own range
 * @param dimensions dimension filter values by dimension key; empty lists mean all
 * @param linkage values clicked on other widgets, by dimension key
 * @param refresh skip the result cache
 * @param draft read the draft (editors only)
 */
public record FilterState(
    @Nullable TimeRange time,
    Map<String, List<String>> dimensions,
    Map<String, List<String>> linkage,
    boolean refresh,
    boolean draft) {

  public static final FilterState NONE = new FilterState(null, Map.of(), Map.of(), false, false);

  public FilterState {
    dimensions = dimensions == null ? Map.of() : Copies.map(dimensions);
    linkage = linkage == null ? Map.of() : Copies.map(linkage);
  }
}
