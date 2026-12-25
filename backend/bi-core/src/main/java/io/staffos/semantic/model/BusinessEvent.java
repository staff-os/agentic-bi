package io.staffos.semantic.model;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;

/**
 * A business event (campaign, release, outage) used as a candidate explanation in attribution.
 *
 * @param id stable id
 * @param type campaign, release, incident, policy
 * @param name what happened
 * @param start first day
 * @param end last day
 * @param metrics metric keys it may affect
 * @param scope dimension values it affects, e.g. {@code channel -> [直播]}
 * @param source where it was recorded
 * @param confidence 0..1
 */
public record BusinessEvent(
        String id,
        String type,
        String name,
        LocalDate start,
        LocalDate end,
        List<String> metrics,
        Map<String, List<String>> scope,
        String source,
        double confidence) {

    public BusinessEvent {
        metrics = io.staffos.common.Copies.list(metrics);
        scope = io.staffos.common.Copies.map(scope);
    }

    /** True when the event overlaps the closed range [from, to]. */
    public boolean overlaps(LocalDate from, LocalDate to) {
        return !end.isBefore(from) && !start.isAfter(to);
    }
}
