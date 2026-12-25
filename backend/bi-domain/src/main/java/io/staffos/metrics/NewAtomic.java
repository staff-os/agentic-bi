package io.staffos.metrics;

import io.staffos.semantic.model.Enums.Polarity;
import java.util.List;
import java.util.Locale;
import org.jspecify.annotations.Nullable;

/**
 * A new atomic metric created from metric management, whose first version goes straight to review.
 *
 * @param key metric key
 * @param name display name
 * @param synonyms names users say
 * @param description definition in plain words
 * @param dataset source dataset key
 * @param unit unit
 * @param format number, percent or currency
 * @param polarity which direction is good
 * @param definition how the metric computes on {@code dataset}
 * @param reason why it is needed
 */
public record NewAtomic(
        String key,
        String name,
        List<String> synonyms,
        String description,
        String dataset,
        String unit,
        String format,
        Polarity polarity,
        @Nullable Definition definition,
        String reason) {

    public NewAtomic {
        key = key == null ? "" : key.strip();
        name = name == null ? "" : name.strip();
        synonyms =
                synonyms == null
                        ? List.of()
                        : synonyms.stream()
                                .map(String::strip)
                                .filter(x -> !x.isEmpty())
                                .distinct()
                                .toList();
        description = description == null ? "" : description.strip();
        dataset = dataset == null ? "" : dataset.strip();
        unit = unit == null ? "" : unit.strip();
        format = format == null || format.isBlank() ? "number" : format.toLowerCase(Locale.ROOT);
        polarity = polarity == null ? Polarity.HIGHER_BETTER : polarity;
        reason = reason == null ? "" : reason;
    }
}
