package io.staffos.dashboard;

import io.staffos.common.Copies;
import io.staffos.query.protocol.TimeSpec.TimeRange;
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
 * @param drill the viewer's drill-down path on this widget, coarsest step first
 */
public record FilterState(
        @Nullable TimeRange time,
        Map<String, List<String>> dimensions,
        Map<String, List<String>> linkage,
        boolean refresh,
        boolean draft,
        List<DrillStep> drill) {

    public static final FilterState NONE =
            new FilterState(null, Map.of(), Map.of(), false, false, List.of());

    public FilterState {
        dimensions = dimensions == null ? Map.of() : Copies.map(dimensions);
        linkage = linkage == null ? Map.of() : Copies.map(linkage);
        drill = Copies.list(drill);
    }

    /** Filter values without a drill-down. */
    public FilterState(
            @Nullable TimeRange time,
            Map<String, List<String>> dimensions,
            Map<String, List<String>> linkage,
            boolean refresh,
            boolean draft) {
        this(time, dimensions, linkage, refresh, draft, List.of());
    }

    /** The same values with another drill-down path. */
    public FilterState withDrill(List<DrillStep> path) {
        return new FilterState(time, dimensions, linkage, refresh, draft, path);
    }
}
