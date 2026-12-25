package io.staffos.semantic.model;

import io.staffos.semantic.model.Enums.MetricType;
import io.staffos.semantic.model.Enums.Polarity;
import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * A business metric. Its computation lives in {@link MetricCaliber} versions.
 *
 * @param key stable key, e.g. {@code gmv}
 * @param name display name
 * @param synonyms names users say; take part in search
 * @param description definition in plain words
 * @param domain owning domain key
 * @param type atomic, derived or composite
 * @param unit unit such as CNY or %
 * @param format number, percent or currency
 * @param polarity which direction is good
 * @param defaultCaliber the caliber id used when a query names none
 * @param owner responsible person
 * @param dependsOn metric keys a derived or composite metric uses
 */
public record Metric(
        String key,
        String name,
        List<String> synonyms,
        String description,
        String domain,
        MetricType type,
        String unit,
        String format,
        Polarity polarity,
        @Nullable String defaultCaliber,
        String owner,
        List<String> dependsOn,
        @com.fasterxml.jackson.annotation.JsonInclude(
                        com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
                @Nullable Boolean offline) {
    public Metric {
        synonyms = io.staffos.common.Copies.list(synonyms);
        dependsOn = io.staffos.common.Copies.list(dependsOn);
    }

    /** The same metric with a different default caliber. */
    public Metric withDefaultCaliber(String caliberId) {
        return new Metric(
                key,
                name,
                synonyms,
                description,
                domain,
                type,
                unit,
                format,
                polarity,
                caliberId,
                owner,
                dependsOn,
                offline);
    }

    /** The same metric with one more synonym. */
    public Metric withSynonym(String synonym) {
        List<String> next = new java.util.ArrayList<>(synonyms);
        if (!next.contains(synonym)) {
            next.add(synonym);
        }
        return new Metric(
                key,
                name,
                next,
                description,
                domain,
                type,
                unit,
                format,
                polarity,
                defaultCaliber,
                owner,
                dependsOn,
                offline);
    }

    public Metric governed(String nextOwner, boolean disabled) {
        return new Metric(
                key,
                name,
                synonyms,
                description,
                domain,
                type,
                unit,
                format,
                polarity,
                defaultCaliber,
                nextOwner,
                dependsOn,
                disabled ? Boolean.TRUE : null);
    }
}
