package io.staffos.semantic.model;

import io.staffos.language.Vocabulary;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/** 可按相同计数单位逐行计价。仅说明单位类型，不证明可加性，也不允许跨包装换算。 */
public final class CountUnit {
    private static final Vocabulary LEXICON = Vocabulary.of("units", "und");
    private static final Set<String> UNITS = Set.copyOf(LEXICON.terms("quantity.countable"));

    private CountUnit() {}

    public static boolean recognized(@Nullable String unit) {
        return unit != null && UNITS.contains(unit);
    }
}
