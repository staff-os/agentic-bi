package io.staffos.query;

import io.staffos.common.Scope;
import io.staffos.query.result.Lineage.FieldTrace;
import io.staffos.query.result.Lineage.MetricTrace;
import io.staffos.query.result.UsageNote;
import io.staffos.query.time.ResolvedTime;
import io.staffos.semantic.model.SemanticModel;
import io.staffos.semantic.model.UsageRule;
import io.staffos.semantic.service.SemanticSearch;
import java.time.LocalDate;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/**
 * Which usage rules apply to a query. Only what the query reads decides: the same query says the
 * same thing in a conversation, on a dashboard, in a file and in a report.
 */
final class UsageRules {
  /** Notes shown with one result. */
  static final int MAX = 3;

  private static final Set<String> USED = Set.of("DIMENSION", "QUERY_FILTER");

  private UsageRules() {}

  /** The notes for a query, the strongest first. */
  static List<UsageNote> of(
      SemanticModel model,
      List<MetricTrace> metrics,
      List<FieldTrace> fields,
      @Nullable ResolvedTime time,
      Scope scope) {
    List<UsageRule> rules = model.rules(scope.tenant());
    if (rules.isEmpty()) {
      return List.of();
    }
    Set<String> read = new HashSet<>();
    metrics.forEach(m -> read.add(m.key()));
    Set<String> by = new HashSet<>();
    for (FieldTrace f : fields) {
      if (USED.contains(f.role())) {
        model
            .dataset(f.dataset())
            .flatMap(ds -> ds.field(f.fieldKey()))
            .map(field -> field.dimension())
            .ifPresent(by::add);
      }
    }
    return rules.stream()
        .filter(r -> r.metrics().isEmpty() || r.metrics().stream().anyMatch(read::contains))
        .filter(r -> r.dimensions().isEmpty() || r.dimensions().stream().anyMatch(by::contains))
        .filter(r -> covers(r, time))
        .filter(r -> visible(r, model, scope))
        .sorted(Comparator.comparing(UsageRule::level))
        .map(r -> new UsageNote(r.level(), r.text()))
        .distinct()
        .limit(MAX)
        .toList();
  }

  /** Whether the query reads any day the rule is about, in a comparison period too. */
  private static boolean covers(UsageRule r, @Nullable ResolvedTime t) {
    return t == null
        || overlaps(r, t.start(), t.end())
        || t.compare().values().stream().anyMatch(p -> overlaps(r, p.start(), p.end()));
  }

  private static boolean overlaps(UsageRule r, LocalDate start, LocalDate end) {
    LocalDate from = r.from();
    LocalDate to = r.to();
    return (from == null || !end.isBefore(from)) && (to == null || !start.isAfter(to));
  }

  /** A rule may name everything it is about, so its reader has to be allowed to see all of it. */
  static boolean visible(UsageRule r, SemanticModel model, Scope scope) {
    return r.metrics().stream()
            .flatMap(k -> model.metric(k).stream())
            .allMatch(m -> SemanticSearch.visible(model, m.domain(), scope))
        && r.dimensions().stream()
            .flatMap(k -> model.dimension(k).stream())
            .allMatch(d -> SemanticSearch.visible(model, d.domain(), scope));
  }
}
