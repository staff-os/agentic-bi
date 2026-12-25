package io.staffos.semantic.service;

import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.semantic.model.Enums.CaliberStatus;
import io.staffos.semantic.model.MetricCaliber;
import io.staffos.semantic.model.SemanticModel;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * Picks the caliber for a metric, first match wins: an explicit version in the query, the user's
 * personal caliber, the domain default. With no usable default the metric is ambiguous and the
 * agent asks the user.
 */
public final class CaliberResolver {

    /** Where the chosen caliber came from; recorded in the result's lineage. */
    public enum Source {
        EXPLICIT,
        PERSONAL,
        DEFAULT
    }

    /**
     * The chosen caliber.
     *
     * @param caliber the version
     * @param source why it was chosen
     */
    public record Resolved(MetricCaliber caliber, Source source) {}

    /**
     * Resolves the caliber of one metric.
     *
     * @param model semantic snapshot
     * @param metricKey metric key
     * @param explicitCaliber caliber id from the query, or null
     * @param userId the requesting user, for personal calibers
     */
    public Resolved resolve(
            SemanticModel model,
            String metricKey,
            @Nullable String explicitCaliber,
            String userId) {
        if (explicitCaliber != null) {
            MetricCaliber c =
                    model.caliber(explicitCaliber)
                            .filter(x -> x.metric().equals(metricKey))
                            .orElseThrow(() ->
                                    new BiException(
                                            ErrorCode.UNKNOWN_FIELD,
                                            "Caliber "
                                                    + explicitCaliber
                                                    + " is not a caliber of "
                                                    + metricKey,
                                            Map.of(
                                                    "metric",
                                                    metricKey,
                                                    "available",
                                                    activeIds(model, metricKey))));
            if (c.status() != CaliberStatus.ACTIVE) {
                throw new BiException(
                        ErrorCode.CALIBER_CONFLICT,
                        "Caliber "
                                + c.id()
                                + " is "
                                + c.status().name().toLowerCase(java.util.Locale.ROOT),
                        Map.of(
                                "metric",
                                metricKey,
                                "current",
                                String.valueOf(
                                        model.metric(metricKey)
                                                .map(m -> m.defaultCaliber())
                                                .orElse(null)),
                                "available",
                                activeIds(model, metricKey)));
            }
            return new Resolved(c, Source.EXPLICIT);
        }
        String personal = model.userMemory(userId).personalCalibers().get(metricKey);
        if (personal != null) {
            var c = model.caliber(personal).filter(x -> x.status() == CaliberStatus.ACTIVE);
            if (c.isPresent()) {
                return new Resolved(c.get(), Source.PERSONAL);
            }
        }
        var metric =
                model.metric(metricKey)
                        .orElseThrow(() ->
                                new BiException(
                                        ErrorCode.UNKNOWN_FIELD,
                                        "Metric " + metricKey + " does not exist",
                                        Map.of("field", metricKey)));
        String def = metric.defaultCaliber();
        var c =
                def == null
                        ? java.util.Optional.<MetricCaliber>empty()
                        : model.caliber(def).filter(x -> x.status() == CaliberStatus.ACTIVE);
        if (c.isPresent()) {
            return new Resolved(c.get(), Source.DEFAULT);
        }
        throw new BiException(
                ErrorCode.AMBIGUOUS_FIELD,
                "Metric " + metricKey + " has no default caliber; choose one",
                Map.of("metric", metricKey, "candidates", activeIds(model, metricKey)));
    }

    private static List<String> activeIds(SemanticModel model, String metricKey) {
        return model.calibersOf(metricKey).stream()
                .filter(c -> c.status() == CaliberStatus.ACTIVE)
                .map(MetricCaliber::id)
                .toList();
    }
}
