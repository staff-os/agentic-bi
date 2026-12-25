package io.staffos.common;

import java.util.List;
import java.util.Map;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/**
 * Defensive immutable copies that treat a missing collection as empty. Records deserialized from
 * JSON or YAML receive null for absent fields; these helpers keep them null-free.
 */
public final class Copies {
    private Copies() {}

    public static <T> List<T> list(@Nullable List<T> items) {
        return items == null ? List.of() : List.copyOf(items);
    }

    public static <T> Set<T> set(@Nullable Set<T> items) {
        return items == null
                ? Set.of()
                : java.util.Collections.unmodifiableSet(new java.util.LinkedHashSet<>(items));
    }

    public static <K, V> Map<K, V> map(@Nullable Map<K, V> items) {
        return items == null
                ? Map.of()
                : java.util.Collections.unmodifiableMap(new java.util.LinkedHashMap<>(items));
    }
}
