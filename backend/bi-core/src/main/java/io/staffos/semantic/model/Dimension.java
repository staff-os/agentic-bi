package io.staffos.semantic.model;

import io.staffos.semantic.model.Enums.DimensionType;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import org.jspecify.annotations.Nullable;

/**
 * A dimension, its values and their aliases.
 *
 * @param key stable key
 * @param name display name
 * @param synonyms names users say
 * @param domain owning domain key
 * @param type normal, time, geo or hierarchy
 * @param parent the coarser dimension this one rolls up to (province -> area)
 * @param values known values and their aliases; empty for open-ended dimensions
 */
public record Dimension(
    String key,
    String name,
    List<String> synonyms,
    String domain,
    DimensionType type,
    @Nullable String parent,
    List<DimensionValue> values) {

  public Dimension {
    synonyms = io.staffos.common.Copies.list(synonyms);
    values = io.staffos.common.Copies.list(values);
  }

  /** Normalizes a user value ("华东区") to the canonical value ("华东"); unknown values pass. */
  public String normalize(String raw) {
    return findValue(raw).map(DimensionValue::value).orElse(raw);
  }

  /** The canonical value whose value or alias equals {@code raw}, ignoring case. */
  public Optional<DimensionValue> findValue(String raw) {
    String needle = raw.trim().toLowerCase(Locale.ROOT);
    return values.stream()
        .filter(v ->
            v.value().toLowerCase(Locale.ROOT).equals(needle)
                || v.aliases().stream().anyMatch(a -> a.toLowerCase(Locale.ROOT).equals(needle)))
        .findFirst();
  }

  /** The same dimension with one more synonym. */
  public Dimension withSynonym(String synonym) {
    if (synonyms.contains(synonym)) {
      return this;
    }
    List<String> next = new java.util.ArrayList<>(synonyms);
    next.add(synonym);
    return new Dimension(key, name, next, domain, type, parent, values);
  }

  /** The same dimension with one more alias on a value (creates the value when missing). */
  public Dimension withValueAlias(String value, String alias) {
    List<DimensionValue> next = new java.util.ArrayList<>();
    boolean found = false;
    for (DimensionValue v : values) {
      if (v.value().equals(value)) {
        next.add(v.withAlias(alias));
        found = true;
      } else {
        next.add(v);
      }
    }
    if (!found) {
      next.add(new DimensionValue(value, List.of(alias)));
    }
    return new Dimension(key, name, synonyms, domain, type, parent, next);
  }

  /**
   * A known value with aliases.
   *
   * @param value canonical value
   * @param aliases other spellings
   */
  public record DimensionValue(String value, List<String> aliases) {
    public DimensionValue {
      aliases = io.staffos.common.Copies.list(aliases);
    }

    DimensionValue withAlias(String alias) {
      if (aliases.contains(alias)) {
        return this;
      }
      List<String> next = new java.util.ArrayList<>(aliases);
      next.add(alias);
      return new DimensionValue(value, next);
    }
  }
}
