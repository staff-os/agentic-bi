package io.staffos.evolution;

import io.staffos.agent.memory.AnswerFeedback;
import io.staffos.agent.memory.AnswerFeedbackStore;
import io.staffos.common.Scope;
import io.staffos.semantic.model.VerifiedQuery;
import io.staffos.semantic.service.SemanticRepository;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/** Tells stewards when cards and complaints pile up, and which complaint keeps coming back. */
public final class FeedbackSignals {
  static final int MANY = 30;
  static final Duration LONG = Duration.ofDays(7);
  private static final Duration WINDOW = Duration.ofDays(90);
  private static final int MAX_RATED = 500;
  private static final int MIN_TIMES = 3;
  private static final int MIN_PEOPLE = 2;
  private static final int MAX_REPEATED = 5;

  private final EvolutionService evolution;
  private final AnswerFeedbackStore feedback;
  private final SemanticRepository semantics;
  private final Clock clock;

  public FeedbackSignals(
      EvolutionService evolution,
      AnswerFeedbackStore feedback,
      SemanticRepository semantics,
      Clock clock) {
    this.evolution = evolution;
    this.feedback = feedback;
    this.semantics = semantics;
    this.clock = clock;
  }

  /**
   * A comment several people left.
   *
   * @param text the latest wording
   * @param people how many people
   * @param times how often
   */
  public record Repeated(String text, int people, int times) {}

  /**
   * What waits for the stewards.
   *
   * @param waiting undecided cards and answers rated down since a steward last acted
   * @param oldest since when the oldest of them waits; null when nothing does
   * @param remind whether it is time to look at them
   * @param repeated comments that may deserve a usage rule
   */
  public record Signals(
      int waiting, @Nullable Instant oldest, boolean remind, List<Repeated> repeated) {}

  /** For the caller's tenant; stewards only. */
  public Signals read(Scope steward) {
    EvolutionService.requireSteward(steward);
    Instant acted = Instant.EPOCH;
    List<Instant> waiting = new ArrayList<>();
    for (SettlementCard c : evolution.cards(steward)) {
      if (c.status() == CardStatus.PENDING) {
        waiting.add(c.createdAt());
      } else if (c.reviewedBy() != null && c.updatedAt().isAfter(acted)) {
        acted = c.updatedAt();
      }
    }
    for (VerifiedQuery q : semantics.current().verifiedQueries(steward.tenant())) {
      if (q.tenant() != null && q.lastVerified().isAfter(acted)) {
        acted = q.lastVerified();
      }
    }
    List<AnswerFeedback> down =
        feedback.recent(steward.tenant(), "down", clock.instant().minus(WINDOW), MAX_RATED);
    for (AnswerFeedback f : down) {
      if (f.updatedAt().isAfter(acted)) {
        waiting.add(f.updatedAt());
      }
    }
    Instant oldest = waiting.stream().min(Comparator.naturalOrder()).orElse(null);
    boolean late = oldest != null && oldest.plus(LONG).isBefore(clock.instant());
    return new Signals(waiting.size(), oldest, waiting.size() >= MANY || late, repeated(down));
  }

  private static List<Repeated> repeated(List<AnswerFeedback> down) {
    Map<String, List<AnswerFeedback>> same = new LinkedHashMap<>();
    for (AnswerFeedback f : down) {
      String comment = f.comment();
      String words =
          comment == null
              ? ""
              : comment
                  .toLowerCase(Locale.ROOT)
                  .replaceAll("[\\s\\p{Punct}\\p{IsPunctuation}]+", "");
      if (!words.isEmpty()) {
        same.computeIfAbsent(words, k -> new ArrayList<>()).add(f);
      }
    }
    return same.values().stream()
        .map(l ->
            new Repeated(
                String.valueOf(l.getFirst().comment()),
                (int) l.stream().map(AnswerFeedback::owner).distinct().count(),
                l.size()))
        .filter(r -> r.times() >= MIN_TIMES && r.people() >= MIN_PEOPLE)
        .sorted(Comparator.comparingInt(Repeated::times).reversed())
        .limit(MAX_REPEATED)
        .toList();
  }
}
