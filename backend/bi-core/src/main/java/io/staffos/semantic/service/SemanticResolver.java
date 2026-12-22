package io.staffos.semantic.service;

import io.staffos.common.Scope;
import io.staffos.semantic.model.Dimension;
import io.staffos.semantic.model.Metric;
import io.staffos.semantic.model.SemanticModel;
import io.staffos.semantic.model.UsageRule;
import io.staffos.semantic.service.SemanticSearch.Hit;
import io.staffos.semantic.service.SemanticSearch.Kind;
import java.time.LocalDate;
import java.util.ArrayDeque;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.Predicate;
import org.jspecify.annotations.Nullable;

/**
 * Says what business words mean before anything is queried. A word counts as resolved only when it
 * names exactly one thing the user may see; anything else is left for the asker to settle.
 */
public final class SemanticResolver {
  /** At most this many words per call. */
  public static final int MAX_TERMS = 5;

  /** The longest word. */
  public static final int MAX_LENGTH = 50;

  /** At most this many meanings per word. */
  static final int MAX_MEANINGS = 5;

  private static final int MAX_NOTES = 5;

  private final SemanticSearch search = new SemanticSearch();

  /** How sure the meaning of a word is. */
  public enum Status {
    /** The word names exactly one thing. */
    RESOLVED,
    /** The word names several things, or is only part of a name. */
    AMBIGUOUS,
    /** Nothing the user may see goes by this word. */
    NOT_FOUND
  }

  /** A key with its display name. */
  public record Named(String key, String name) {}

  /**
   * What the tenant wants users of a metric or dimension to know.
   *
   * @param from first day of the data it is about; null for no start
   * @param to last day of the data it is about; null for no end
   */
  public record Note(
      UsageRule.Level level, String text, @Nullable LocalDate from, @Nullable LocalDate to) {}

  /**
   * One thing a word may stand for.
   *
   * @param kind metric, dimension or dimension value
   * @param key metric or dimension key
   * @param name display name
   * @param value the canonical value, for values only
   * @param matchedOn key, name, synonym, value or alias
   * @param matchedText the text that matched
   * @param exact the whole word matched
   * @param description the metric's definition, for metrics only
   * @param caliber how the metric is calculated by default, for metrics only
   * @param dimensions what the metric can be split and filtered by, for metrics only
   * @param notes usage notes, the strongest first
   */
  public record Meaning(
      Kind kind,
      String key,
      String name,
      @Nullable String value,
      String matchedOn,
      String matchedText,
      boolean exact,
      @Nullable String description,
      @Nullable String caliber,
      List<Named> dimensions,
      List<Note> notes) {
    public Meaning {
      dimensions = io.staffos.common.Copies.list(dimensions);
      notes = io.staffos.common.Copies.list(notes);
    }
  }

  /**
   * What a word means.
   *
   * @param term the word as given
   * @param total how many meanings there are, also when fewer are listed
   */
  public record Resolution(String term, Status status, List<Meaning> meanings, int total) {
    public Resolution {
      meanings = io.staffos.common.Copies.list(meanings);
    }
  }

  /**
   * Resolves each word on its own, in the given order.
   *
   * @param model the model with the words of the user's tenant
   */
  public List<Resolution> resolve(SemanticModel model, List<String> terms, Scope scope) {
    return terms.stream().map(t -> resolve(model, t, scope)).toList();
  }

  private Resolution resolve(SemanticModel model, String term, Scope scope) {
    List<Hit> hits = search.search(model, term, scope);
    List<Hit> exact = hits.stream().filter(Hit::exact).toList();
    // 一个字的名称几乎会出现在任何词里，不能作为相近的含义。
    List<Hit> found =
        exact.isEmpty() ? hits.stream().filter(h -> h.matchedText().length() > 1).toList() : exact;
    Status status =
        found.isEmpty() ? Status.NOT_FOUND : exact.size() == 1 ? Status.RESOLVED : Status.AMBIGUOUS;
    return new Resolution(
        term,
        status,
        found.stream().limit(MAX_MEANINGS).map(h -> meaning(model, h, scope)).toList(),
        found.size());
  }

  private static Meaning meaning(SemanticModel model, Hit h, Scope scope) {
    Metric metric = h.kind() == Kind.METRIC ? model.metric(h.key()).orElse(null) : null;
    Set<String> about = metric == null ? Set.of() : withParts(model, metric);
    Predicate<UsageRule> concerns =
        metric == null
            ? r -> r.dimensions().contains(h.key())
            : r -> r.metrics().stream().anyMatch(about::contains);
    return new Meaning(
        h.kind(),
        h.key(),
        h.name(),
        h.kind() == Kind.DIMENSION_VALUE ? h.value() : null,
        h.matchedOn(),
        h.matchedText(),
        h.exact(),
        metric == null ? null : metric.description(),
        metric == null
            ? null
            : model
                .caliber(String.valueOf(metric.defaultCaliber()))
                .map(c -> CaliberText.describe(c, model))
                .orElse(null),
        metric == null
            ? List.of()
            : dimensionsOf(model, metric, scope).stream()
                .map(d -> new Named(d.key(), d.name()))
                .toList(),
        model.rules(scope.tenant()).stream()
            .filter(concerns)
            .filter(r -> visible(r, model, scope))
            .sorted(Comparator.comparing(UsageRule::level))
            .limit(MAX_NOTES)
            .map(r -> new Note(r.level(), r.text(), r.from(), r.to()))
            .toList());
  }

  /** The metric and every metric it is calculated from. */
  private static Set<String> withParts(SemanticModel model, Metric metric) {
    Set<String> out = new HashSet<>();
    Deque<Metric> open = new ArrayDeque<>(List.of(metric));
    while (!open.isEmpty()) {
      Metric m = open.pop();
      if (out.add(m.key())) {
        m.dependsOn().forEach(k -> model.metric(k).ifPresent(open::push));
      }
    }
    return out;
  }

  /** What the user may split and filter a metric by: every dataset behind it has the dimension. */
  public static List<Dimension> dimensionsOf(SemanticModel model, Metric metric, Scope scope) {
    List<String> sources = model.datasetsOf(metric.key());
    return sources.isEmpty()
        ? List.of()
        : model.dimensions().stream()
            .filter(d -> SemanticSearch.visible(model, d.domain(), scope))
            .filter(d ->
                sources.stream()
                    .allMatch(k ->
                        model
                            .dataset(k)
                            .flatMap(ds -> ds.fieldForDimension(d.key()))
                            .filter(f -> f.sensitivity() <= scope.clearance())
                            .isPresent()))
            .toList();
  }

  /** A rule may name everything it is about, so its reader has to be allowed to see all of it. */
  public static boolean visible(UsageRule r, SemanticModel model, Scope scope) {
    return r.metrics().stream()
            .flatMap(k -> model.metric(k).stream())
            .allMatch(m -> SemanticSearch.visible(model, m.domain(), scope))
        && r.dimensions().stream()
            .flatMap(k -> model.dimension(k).stream())
            .allMatch(d -> SemanticSearch.visible(model, d.domain(), scope));
  }

  /** The status as external tools read it: resolved, ambiguous or not_found. */
  public static String code(Status status) {
    return status.name().toLowerCase(Locale.ROOT);
  }
}
