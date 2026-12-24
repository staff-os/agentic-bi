package io.staffos.evolution;

import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.common.Ids;
import io.staffos.common.Scope;
import io.staffos.query.QueryService;
import io.staffos.query.protocol.SemanticQuery;
import io.staffos.query.result.QueryResult;
import io.staffos.semantic.model.Dataset;
import io.staffos.semantic.model.Dimension;
import io.staffos.semantic.model.Enums.CaliberStatus;
import io.staffos.semantic.model.FieldFilter;
import io.staffos.semantic.model.Metric;
import io.staffos.semantic.model.MetricCaliber;
import io.staffos.semantic.model.SemanticModel;
import io.staffos.semantic.model.SemanticModel.Owned;
import io.staffos.semantic.model.VerifiedQuery;
import io.staffos.semantic.service.CaliberGovernance;
import io.staffos.semantic.service.ConflictArbiter;
import io.staffos.semantic.service.SemanticRepository;
import java.time.Clock;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Runs the evolution loop: detect → card (pending) → steward confirms → caliber draft and replay of
 * verified queries (verifying) → steward activates → active, with rollback. Aliases go live on
 * confirmation unless they would contradict an existing alias.
 */
public final class EvolutionService {
  private final SemanticRepository semantics;
  private final CaliberGovernance governance;
  private final QueryService queries;
  private final Clock clock;
  private final SettlementDetector detector = new SettlementDetector();
  private final ConflictArbiter arbiter = new ConflictArbiter();
  private final Map<String, SettlementCard> cards = new ConcurrentHashMap<>();

  public EvolutionService(
      SemanticRepository semantics,
      CaliberGovernance governance,
      QueryService queries,
      Clock clock) {
    this.semantics = semantics;
    this.governance = governance;
    this.queries = queries;
    this.clock = clock;
  }

  /** Looks for settlements in a user message; returns the new pending cards. */
  public List<SettlementCard> observe(String message, Scope scope) {
    List<SettlementCard> created = new ArrayList<>();
    for (SettlementDetector.Detected d :
        detector.detect(message, semantics.current(scope), scope)) {
      SettlementCard card =
          new SettlementCard(
              Ids.newId("card"),
              d.type(),
              d.title(),
              d.proposal(),
              message,
              scope.userId(),
              CardStatus.PENDING,
              null,
              null,
              clock.instant(),
              scope.tenant());
      cards.put(card.id(), card);
      created.add(card);
    }
    return created;
  }

  /** The cards of the caller's tenant, oldest first. */
  public List<SettlementCard> cards(Scope scope) {
    return cards.values().stream()
        .filter(c -> c.tenant().equals(scope.tenant()))
        .sorted(Comparator.comparing(SettlementCard::createdAt))
        .toList();
  }

  public SettlementCard card(String id, Scope scope) {
    SettlementCard c = cards.get(id);
    if (c == null || !c.tenant().equals(scope.tenant())) {
      throw new BiException(ErrorCode.NOT_FOUND, "No card " + id);
    }
    return c;
  }

  /** A steward accepts a card: aliases go live; caliber changes become a draft and are replayed. */
  public SettlementCard confirm(String id, Scope steward) {
    requireSteward(steward);
    SettlementCard c = expect(id, CardStatus.PENDING, steward);
    SettlementCard next =
        switch (c.type()) {
          case DIMENSION_VALUE_ALIAS -> applyAlias(c, steward);
          case METRIC_CALIBER -> draftAndReplay(c, steward);
        };
    cards.put(id, next);
    return next;
  }

  /** Activates a replayed caliber change. Verified queries on the metric go back to review. */
  public SettlementCard activate(String id, Scope steward) {
    SettlementCard c = expect(id, CardStatus.VERIFYING, steward);
    governance.approve(java.util.Objects.requireNonNull(c.caliber()), steward);
    SettlementCard next = c.with(CardStatus.ACTIVE, c.caliber(), c.replay());
    cards.put(id, next);
    return next;
  }

  /** Points the metric back to its previous caliber. */
  public SettlementCard rollback(String id, Scope steward) {
    SettlementCard c = expect(id, CardStatus.ACTIVE, steward);
    if (c.type() != CardType.METRIC_CALIBER) {
      throw new BiException(ErrorCode.CONFLICT, "Only caliber changes can be rolled back");
    }
    governance.rollback(String.valueOf(c.proposal().get("metric")), steward);
    SettlementCard next = c.with(CardStatus.ROLLED_BACK, c.caliber(), c.replay());
    cards.put(id, next);
    return next;
  }

  public SettlementCard reject(String id, Scope steward) {
    requireSteward(steward);
    SettlementCard c = card(id, steward);
    if (c.status() != CardStatus.PENDING && c.status() != CardStatus.VERIFYING) {
      throw new BiException(ErrorCode.CONFLICT, "Card " + id + " is " + c.status());
    }
    if (c.caliber() != null) {
      governance.retire(c.caliber(), steward);
    }
    SettlementCard next = c.with(CardStatus.REJECTED, c.caliber(), c.replay());
    cards.put(id, next);
    return next;
  }

  private SettlementCard applyAlias(SettlementCard c, Scope steward) {
    String dim = String.valueOf(c.proposal().get("dimension"));
    String value = String.valueOf(c.proposal().get("value"));
    String alias = String.valueOf(c.proposal().get("alias"));
    semantics.requireEditable(Owned.DIMENSION, dim, steward);
    SemanticModel model = semantics.current(steward);
    for (Dimension d : model.dimensions()) {
      var existing = d.findValue(alias);
      if (existing.isPresent() && !existing.get().value().equals(value)) {
        var outcome =
            arbiter.decide(
                new ConflictArbiter.Claim(alias, existing.get().value(), 1.0, true),
                new ConflictArbiter.Claim(alias, value, 0.6, false));
        throw new BiException(
            ErrorCode.CONFLICT,
            "「" + alias + "」已是「" + existing.get().value() + "」的别名",
            Map.of("arbiter", outcome.name()));
      }
    }
    semantics.update(b -> {
      Dimension d = semantics.current().dimension(dim).orElseThrow();
      return b.putDimension(d.withValueAlias(value, alias));
    });
    return c.with(CardStatus.ACTIVE, null, null);
  }

  private SettlementCard draftAndReplay(SettlementCard c, Scope steward) {
    String metricKey = String.valueOf(c.proposal().get("metric"));
    semantics.requireEditable(Owned.METRIC, metricKey, steward);
    SemanticModel model = semantics.current(steward);
    Metric metric = model.metric(metricKey).orElseThrow();
    MetricCaliber base = model.caliber(String.valueOf(metric.defaultCaliber())).orElseThrow();
    Dataset ds = model.dataset(base.dataset()).orElseThrow();
    String dim = String.valueOf(c.proposal().get("dimension"));
    Dataset.DatasetField field =
        ds.fieldForDimension(dim)
            .orElseThrow(() ->
                new BiException(ErrorCode.INCOMPATIBLE_GRAIN, dim + " is not on " + ds.key()));
    List<FieldFilter> filters = new ArrayList<>(base.filters());
    filters.add(
        new FieldFilter(
            field.key(),
            String.valueOf(c.proposal().get("op")),
            List.of(c.proposal().get("value"))));
    MetricCaliber draft = governance.draftFromDefault(metricKey, filters, c.title());
    governance.submit(draft.id());
    ReplayReport replay = replay(metricKey, draft.id(), steward);
    return c.with(CardStatus.VERIFYING, draft.id(), replay);
  }

  /**
   * Re-runs the metric's verified queries the tenant may see under the current and the candidate
   * caliber.
   */
  ReplayReport replay(String metricKey, String caliberId, Scope scope) {
    SemanticModel current = semantics.current(scope);
    MetricCaliber candidate = current.caliber(caliberId).orElseThrow();
    SemanticModel trial =
        current.toBuilder()
            .putCaliber(candidate.withStatus(CaliberStatus.ACTIVE, "replay"))
            .putMetric(current.metric(metricKey).orElseThrow().withDefaultCaliber(caliberId))
            .build();
    List<ReplayReport.Row> rows = new ArrayList<>();
    double max = 0;
    for (VerifiedQuery vq : current.verifiedQueries(scope.tenant())) {
      if (vq.disabled() || !vq.metrics().contains(metricKey)) {
        continue;
      }
      SemanticQuery q = queries.parser().parse(vq.query());
      double before = total(queries.execute(q, current, scope), metricKey);
      double after = total(queries.execute(q, trial, scope), metricKey);
      double change = before == 0 ? 0 : (after - before) / Math.abs(before);
      max = Math.max(max, Math.abs(change));
      rows.add(new ReplayReport.Row(vq.id(), vq.question(), before, after, change));
    }
    return new ReplayReport(caliberId, rows, max);
  }

  private static double total(QueryResult r, String metric) {
    return r.rows().stream()
        .map(x -> x.get(metric))
        .filter(Number.class::isInstance)
        .mapToDouble(x -> ((Number) x).doubleValue())
        .sum();
  }

  private SettlementCard expect(String id, CardStatus status, Scope scope) {
    SettlementCard c = card(id, scope);
    if (c.status() != status) {
      throw new BiException(
          ErrorCode.CONFLICT, "Card " + id + " is " + c.status() + ", expected " + status);
    }
    return c;
  }

  private static void requireSteward(Scope scope) {
    if (!scope.hasRole(Scope.DATA_STEWARD) && !scope.isAdmin()) {
      throw new BiException(
          ErrorCode.PERMISSION_DENIED, "Only data stewards can change the semantic layer");
    }
  }
}
