package io.staffos.evolution;

import io.staffos.agent.nlq.ParseOutcome;
import io.staffos.agent.nlq.RuleBasedQuestionParser;
import io.staffos.common.BiException;
import io.staffos.common.Scope;
import io.staffos.query.QueryService;
import io.staffos.semantic.model.BusinessTerm;
import io.staffos.semantic.model.Dimension;
import io.staffos.semantic.model.Enums.VerifiedQueryStatus;
import io.staffos.semantic.model.Metric;
import io.staffos.semantic.model.SemanticModel;
import io.staffos.semantic.model.VerifiedQuery;
import io.staffos.semantic.service.SemanticRepository;
import io.staffos.semantic.service.TermConflicts;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import org.jspecify.annotations.Nullable;

/**
 * Finds words the catalog lacks in what users do next: a word nobody knew, followed by the same
 * choice again and again, probably means that choice. It only makes cards; a steward decides, and
 * the usual check runs before a word is used.
 */
public final class ProposalMiner {
  /** How often, by how many people and how unanimously a choice has to be made. */
  static final int MIN_TIMES = 3;

  static final int MIN_PEOPLE = 2;
  static final double MIN_SHARE = 0.8;

  /** Older choices say little about how people talk today. */
  static final Duration WINDOW = Duration.ofDays(90);

  private static final int MAX_CHOICES = 2000;

  private final SemanticRepository semantics;
  private final WordChoices choices;
  private final EvolutionService evolution;
  private final RuleBasedQuestionParser rules;
  private final Clock clock;

  public ProposalMiner(
      SemanticRepository semantics,
      WordChoices choices,
      EvolutionService evolution,
      QueryService queries,
      Clock clock) {
    this.semantics = semantics;
    this.choices = choices;
    this.evolution = evolution;
    this.rules = new RuleBasedQuestionParser(queries::today);
    this.clock = clock;
  }

  /** What a word would be a synonym of. */
  private record Target(BusinessTerm.Kind kind, String key, String name) {}

  private record Word(BusinessTerm.Kind kind, String text) {}

  /** Looks at every tenant; running it again adds nothing. */
  public void run() {
    Instant since = clock.instant().minus(WINDOW);
    Set<String> tenants = new LinkedHashSet<>(choices.tenants(since));
    for (VerifiedQuery q : semantics.current().verifiedQueries()) {
      String tenant = q.tenant();
      if (tenant != null) {
        tenants.add(tenant);
      }
    }
    for (String tenant : tenants) {
      fromChoices(tenant, since);
      fromCorrections(tenant);
    }
  }

  private void fromChoices(String tenant, Instant since) {
    Map<Word, List<WordChoices.Choice>> byWord = new LinkedHashMap<>();
    for (WordChoices.Choice c : choices.choices(tenant, since, MAX_CHOICES)) {
      byWord
          .computeIfAbsent(
              new Word(c.kind(), c.word().strip().toLowerCase(Locale.ROOT)),
              k -> new java.util.ArrayList<>())
          .add(c);
    }
    SemanticModel model = semantics.current(tenant);
    byWord.forEach((word, made) -> {
      Target t = agreed(made, word.kind(), model);
      if (t == null) {
        return;
      }
      SettlementDetector.Detected d = synonym(made.getFirst().word().strip(), t, null);
      // 撤销或驳回之前的选择已经被考虑过，不能再次成为依据。
      Instant decided = evolution.lastDecided(tenant, d);
      List<WordChoices.Choice> fresh =
          decided == null ? made : made.stream().filter(c -> c.at().isAfter(decided)).toList();
      if (t.equals(agreed(fresh, word.kind(), model)) && usable(tenant, d, t, model)) {
        List<WordChoices.Choice> same =
            fresh.stream().filter(c -> c.picked().equals(t.name())).toList();
        evolution.suggest(tenant, d, same);
      }
    });
  }

  /** What enough people picked for a word, or null. */
  private static @Nullable Target agreed(
      List<WordChoices.Choice> made, BusinessTerm.Kind kind, SemanticModel model) {
    Map<String, Integer> times = new LinkedHashMap<>();
    made.forEach(c -> times.merge(c.picked(), 1, Integer::sum));
    for (Map.Entry<String, Integer> e : times.entrySet()) {
      long people =
          made.stream()
              .filter(c -> c.picked().equals(e.getKey()))
              .map(WordChoices.Choice::userId)
              .distinct()
              .count();
      if (e.getValue() >= MIN_TIMES
          && people >= MIN_PEOPLE
          && e.getValue() >= MIN_SHARE * made.size()) {
        return named(e.getKey(), kind, model);
      }
    }
    return null;
  }

  /** The one metric or dimension of that name; null when there is none or more than one. */
  private static @Nullable Target named(String name, BusinessTerm.Kind kind, SemanticModel model) {
    return kind == BusinessTerm.Kind.METRIC
        ? only(model.metrics(), Metric::name, m -> new Target(kind, m.key(), m.name()), name)
        : only(model.dimensions(), Dimension::name, d -> new Target(kind, d.key(), d.name()), name);
  }

  private static <T> @Nullable Target only(
      Collection<T> all, Function<T, String> nameOf, Function<T, Target> target, String name) {
    List<T> found = all.stream().filter(x -> nameOf.apply(x).equals(name)).toList();
    return found.size() == 1 ? target.apply(found.getFirst()) : null;
  }

  /** A steward's own correction of a question with an unknown word settles what it means. */
  private void fromCorrections(String tenant) {
    SemanticModel model = semantics.current(tenant);
    Scope all = everything(tenant);
    for (VerifiedQuery q : model.verifiedQueries(tenant)) {
      if (!tenant.equals(q.tenant())
          || q.status() != VerifiedQueryStatus.ACTIVE
          || q.metrics().size() != 1) {
        continue;
      }
      ParseOutcome.Unrecognized lacks = unrecognized(q.question(), model, all);
      Metric m = model.metric(q.metrics().getFirst()).orElse(null);
      if (lacks == null || lacks.kind() != BusinessTerm.Kind.METRIC || m == null) {
        continue;
      }
      Target t = new Target(lacks.kind(), m.key(), m.name());
      SettlementDetector.Detected d = synonym(lacks.word(), t, "已验证问句「" + q.question() + "」");
      if (evolution.lastDecided(tenant, d) == null && usable(tenant, d, t, model)) {
        evolution.suggest(tenant, d, List.of());
      }
    }
  }

  private ParseOutcome.@Nullable Unrecognized unrecognized(
      String question, SemanticModel model, Scope scope) {
    try {
      return rules.frame(question, model, scope) instanceof ParseOutcome.Clarify c
          ? c.unrecognized()
          : null;
    } catch (BiException e) {
      return null;
    }
  }

  /** Whether the word may be proposed at all; one that is in use by now may not. */
  private static boolean usable(
      String tenant, SettlementDetector.Detected d, Target t, SemanticModel model) {
    BusinessTerm term =
        new BusinessTerm(
            "", tenant, t.kind(), t.key(), null, String.valueOf(d.proposal().get("alias")));
    return TermConflicts.of(model, term, everything(tenant)).blockers().isEmpty();
  }

  private static SettlementDetector.Detected synonym(
      String word, Target t, @Nullable String source) {
    boolean metric = t.kind() == BusinessTerm.Kind.METRIC;
    Map<String, Object> p = new LinkedHashMap<>();
    p.put(metric ? "metric" : "dimension", t.key());
    p.put("alias", word);
    if (source != null) {
      p.put(EvolutionService.SOURCE, source);
    }
    return new SettlementDetector.Detected(
        metric ? CardType.METRIC_SYNONYM : CardType.DIMENSION_SYNONYM,
        (metric ? "指标「" : "维度「") + t.name() + "」新增同义词「" + word + "」",
        p);
  }

  private static Scope everything(String tenant) {
    return new Scope(tenant, "", "system", Set.of(Scope.ADMIN), Map.of(), 3);
  }
}
