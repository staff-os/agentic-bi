package io.staffos.evolution;

import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.common.Hashing;
import io.staffos.common.Ids;
import io.staffos.common.Scope;
import io.staffos.semantic.model.BusinessTerm;
import io.staffos.semantic.model.SemanticModel;
import io.staffos.semantic.service.SemanticRepository;
import io.staffos.semantic.service.SemanticSearch;
import io.staffos.semantic.service.TermConflicts;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.jspecify.annotations.Nullable;

/**
 * Runs the evolution loop: a statement in a conversation becomes a card, and a data steward decides
 * on it. A word goes into use for the steward's tenant once it does not break questions that are
 * read right today, and can be taken back; a caliber change becomes a draft in metric management,
 * where it is replayed and reviewed by somebody else.
 */
public final class EvolutionService {
  /** A rejected change is not proposed again for this long. */
  static final Duration REJECTION_HOLDS = Duration.ofDays(180);

  /** Longest review note. */
  public static final int MAX_NOTE = 500;

  /** Who proposed a card nobody asked for. */
  static final String FOUND = "自动发现";

  /** In a proposal: where it comes from, when that is not a conversation. */
  static final String SOURCE = "source";

  private final SemanticRepository semantics;
  private final ProposalStore store;
  private final SemanticCheck check;
  private final CaliberProposals calibers;
  private final Clock clock;
  private final SettlementDetector detector = new SettlementDetector();

  public EvolutionService(
      SemanticRepository semantics,
      ProposalStore store,
      SemanticCheck check,
      CaliberProposals calibers,
      Clock clock) {
    this.semantics = semantics;
    this.store = store;
    this.check = check;
    this.calibers = calibers;
    this.clock = clock;
  }

  // ------------------------------------------------------------------ detecting

  /**
   * Looks for settlements in a user message. The same change said again adds to its open card.
   *
   * @return the cards that wait for a steward because of this message
   */
  public List<SettlementCard> observe(String sessionId, String message, Scope scope) {
    List<SettlementCard> out = new ArrayList<>();
    for (SettlementDetector.Detected d :
        detector.detect(message, semantics.current().forTenant(scope.tenant()), scope)) {
      if (d.type() == CardType.METRIC_CALIBER && calibers.includes(condition(d.proposal()))) {
        continue;
      }
      SettlementCard card = open(d, scope.tenant(), scope.userId());
      if (card != null) {
        store.addSource(card.id(), sessionId, scope.userId(), message, now());
        out.add(card);
      }
    }
    return out;
  }

  /** The open card for a change, made when there is none; null when it was rejected lately. */
  private @Nullable SettlementCard open(SettlementDetector.Detected d, String tenant, String by) {
    String fingerprint = fingerprint(d);
    Instant at = now();
    // 两个实例同时发现同一说法时，只有一个能建卡，另一个改为补充来源。
    for (int attempt = 0; attempt < 2; attempt++) {
      SettlementCard last = store.latest(tenant, fingerprint).map(this::settled).orElse(null);
      if (last != null && last.status().open()) {
        return last;
      }
      if (last != null
          && last.status() == CardStatus.REJECTED
          && last.updatedAt().plus(REJECTION_HOLDS).isAfter(at)) {
        return null;
      }
      SettlementCard card =
          new SettlementCard(
              Ids.newId("card"),
              d.type(),
              d.title(),
              d.proposal(),
              null,
              0,
              0,
              by,
              CardStatus.PENDING,
              null,
              null,
              null,
              null,
              at,
              at,
              tenant);
      if (store.insert(card, fingerprint)) {
        return card;
      }
    }
    return null;
  }

  private static String fingerprint(SettlementDetector.Detected d) {
    Map<String, Object> change = new TreeMap<>(d.proposal());
    change.remove(SOURCE);
    return Hashing.sha256(d.type() + "|" + change);
  }

  /** When a steward last took back or turned down this change; null when nobody did. */
  @Nullable Instant lastDecided(String tenant, SettlementDetector.Detected d) {
    return store
        .latest(tenant, fingerprint(d))
        .filter(c -> c.status() == CardStatus.REVOKED || c.status() == CardStatus.REJECTED)
        .map(SettlementCard::updatedAt)
        .orElse(null);
  }

  /** Makes a card for a word found in what users did, or adds them to the one that waits. */
  void suggest(String tenant, SettlementDetector.Detected d, List<WordChoices.Choice> because) {
    SettlementCard card = open(d, tenant, FOUND);
    if (card != null) {
      because.forEach(c ->
          store.addSource(
              card.id(),
              c.sessionId(),
              c.userId(),
              "没有识别到「" + c.word() + "」，随后选择了「" + c.picked() + "」",
              c.at().truncatedTo(ChronoUnit.MILLIS)));
    }
  }

  // ------------------------------------------------------------------ reviewing

  /** The cards of the caller's tenant: those waiting first, then the latest. */
  public List<SettlementCard> cards(Scope scope) {
    return store.list(scope.tenant()).stream().map(this::settled).toList();
  }

  public SettlementCard card(String id, Scope scope) {
    return store
        .find(id)
        .filter(c -> c.tenant().equals(scope.tenant()))
        .map(this::settled)
        .orElseThrow(() -> new BiException(ErrorCode.NOT_FOUND, "沉淀卡片不存在"));
  }

  /** Checks what a word would do to known questions and keeps the result on the card. */
  public SettlementCard check(String id, Scope steward) {
    requireSteward(steward);
    SettlementCard c = pending(id, steward);
    if (!c.type().addsWord()) {
      throw new BiException(ErrorCode.CONFLICT, "口径修改由指标评审试算，不在这里检查");
    }
    return replace(c, c.checked(report(c, semantics.current(), steward), now()));
  }

  /**
   * A steward accepts a card. A word is checked again on the spot: anything the steward has not
   * seen, or that has no reason next to it, stops it. A caliber change becomes the steward's draft.
   *
   * @param note why it is right despite the warnings
   */
  public SettlementCard confirm(String id, @Nullable String note, Scope steward) {
    requireSteward(steward);
    String why = note(note);
    SettlementCard c = pending(id, steward);
    return switch (c.type()) {
      case DIMENSION_VALUE_ALIAS, METRIC_SYNONYM, DIMENSION_SYNONYM -> addWord(c, why, steward);
      case METRIC_CALIBER -> draft(c, steward);
    };
  }

  public SettlementCard reject(String id, @Nullable String note, Scope steward) {
    requireSteward(steward);
    SettlementCard c = pending(id, steward);
    return replace(c, c.decided(CardStatus.REJECTED, steward.userId(), note(note), now()));
  }

  /** Puts a word into use for the steward's tenant. */
  private SettlementCard addWord(SettlementCard c, @Nullable String why, Scope steward) {
    SemanticModel model = semantics.current();
    CheckReport report = report(c, model, steward);
    CheckReport seen = c.check();
    if (!report.blockers().isEmpty()) {
      replace(c, c.checked(report, now()));
      throw new BiException(ErrorCode.CONFLICT, "不能生效：" + String.join("；", report.blockers()));
    }
    if (!report.warnings().isEmpty()) {
      if (seen == null || !report.sameAs(seen)) {
        replace(c, c.checked(report, now()));
        throw new BiException(ErrorCode.CONFLICT, "检查结果有更新，请核对后再确认");
      }
      if (why == null) {
        throw new BiException(ErrorCode.CONFLICT, "请填写确认理由");
      }
    }
    // 先占用卡片，再发布语义，避免两位管理员同时处理。发布失败则退回待确认。
    SettlementCard live =
        replace(
            c, c.checked(report, now()).decided(CardStatus.ACTIVE, steward.userId(), why, now()));
    try {
      semantics.update(b -> {
        requireUnchanged(model);
        return b.putTerm(term(c, model));
      });
    } catch (RuntimeException e) {
      store.update(c.checked(report, now()), live);
      throw e;
    }
    return live;
  }

  private void requireUnchanged(SemanticModel model) {
    if (semantics.current().version() != model.version()) {
      throw new BiException(ErrorCode.CONFLICT, "语义模型已更新，请重新检查后再确认");
    }
  }

  private CheckReport report(SettlementCard c, SemanticModel model, Scope steward) {
    BusinessTerm term = term(c, model);
    TermConflicts.Findings names =
        TermConflicts.of(model.forTenant(steward.tenant()), term, steward);
    if (!names.blockers().isEmpty()) {
      return new CheckReport(
          model.version(), names.blockers(), List.of(), 0, 0, 0, List.of(), List.of(), now());
    }
    SemanticModel next = model.toBuilder().putTerm(term).build();
    CheckReport r = check.run(model, next, term.text(), c.evidence(), steward);
    List<String> warnings = new ArrayList<>(names.warnings());
    warnings.addAll(r.warnings());
    return new CheckReport(
        r.modelVersion(),
        r.blockers(),
        warnings,
        r.total(),
        r.covering(),
        r.fixed(),
        r.broken(),
        r.changed(),
        r.checkedAt());
  }

  /** The word a card proposes, for the card's tenant; refused when what it names is gone. */
  private static BusinessTerm term(SettlementCard c, SemanticModel model) {
    BusinessTerm t =
        switch (c.type()) {
          case DIMENSION_VALUE_ALIAS ->
              word(c, BusinessTerm.Kind.VALUE, c.get("dimension"), c.get("value"));
          case DIMENSION_SYNONYM -> word(c, BusinessTerm.Kind.DIMENSION, c.get("dimension"), null);
          case METRIC_SYNONYM -> word(c, BusinessTerm.Kind.METRIC, c.get("metric"), null);
          case METRIC_CALIBER -> throw new IllegalArgumentException("Not a word: " + c.id());
        };
    if (nameOf(t, model) == null) {
      throw new BiException(ErrorCode.CONFLICT, "这个词指向的指标、维度或取值已不存在，请驳回这张卡片");
    }
    return t;
  }

  private static BusinessTerm word(
      SettlementCard c, BusinessTerm.Kind kind, String target, @Nullable String value) {
    return new BusinessTerm(c.id(), c.tenant(), kind, target, value, c.get("alias"));
  }

  /** What a term stands for, in the words of the catalog; null when it is gone. */
  private static @Nullable String nameOf(BusinessTerm t, SemanticModel model) {
    String value = t.value();
    return switch (t.kind()) {
      case METRIC -> model.metric(t.target()).map(m -> "指标「" + m.name() + "」").orElse(null);
      case DIMENSION -> model.dimension(t.target()).map(d -> "维度「" + d.name() + "」").orElse(null);
      case VALUE ->
          model
              .dimension(t.target())
              .filter(d -> value != null && d.findValue(value).isPresent())
              .map(d -> d.name() + "「" + value + "」")
              .orElse(null);
    };
  }

  // ------------------------------------------------------------------ words in use

  /**
   * A word in use.
   *
   * @param id its card
   * @param text the word
   * @param meaning what it stands for
   * @param shared every tenant uses it
   * @param revocable whether the caller may take it back
   * @param shareable whether the caller may let every tenant use it
   */
  public record Word(
      String id,
      String text,
      String meaning,
      boolean shared,
      boolean revocable,
      boolean shareable) {}

  /** The words the caller's tenant uses beyond the catalog's own names. */
  public List<Word> words(Scope steward) {
    requireSteward(steward);
    SemanticModel model = semantics.current();
    List<Word> out = new ArrayList<>();
    for (BusinessTerm t : model.terms()) {
      if (!t.visibleTo(steward.tenant()) || !visible(t, model, steward)) {
        continue;
      }
      String meaning = nameOf(t, model);
      boolean shared = t.tenant() == null;
      boolean own =
          !shared
              || store.find(t.id()).filter(c -> c.tenant().equals(steward.tenant())).isPresent();
      out.add(
          new Word(
              t.id(),
              t.text(),
              meaning == null ? "已删除的对象" : meaning,
              shared,
              own && (!shared || steward.isAdmin()),
              !shared && steward.isAdmin()));
    }
    return out;
  }

  private static boolean visible(BusinessTerm t, SemanticModel model, Scope scope) {
    String domain =
        t.kind() == BusinessTerm.Kind.METRIC
            ? model.metric(t.target()).map(m -> m.domain()).orElse(null)
            : model.dimension(t.target()).map(d -> d.domain()).orElse(null);
    return domain == null || SemanticSearch.visible(model, domain, scope);
  }

  /** Takes a word back: questions are read as they were before it. */
  public SettlementCard revoke(String id, @Nullable String note, Scope steward) {
    requireSteward(steward);
    String why = note(note);
    SettlementCard c = card(id, steward);
    BusinessTerm t = inUse(c);
    if (t.tenant() == null && !steward.isAdmin()) {
      throw new BiException(ErrorCode.PERMISSION_DENIED, "所有租户共用的用词只能由平台管理员撤销");
    }
    SettlementCard gone = replace(c, c.decided(CardStatus.REVOKED, steward.userId(), why, now()));
    try {
      semantics.update(b -> b.removeTerm(id));
    } catch (RuntimeException e) {
      store.update(c, gone);
      throw e;
    }
    return gone;
  }

  /** Lets every tenant use a word, once it does not break what any of them asks. */
  public SettlementCard share(String id, Scope admin) {
    if (!admin.isAdmin()) {
      throw new BiException(ErrorCode.PERMISSION_DENIED, "只有平台管理员可以设为所有租户共用");
    }
    SettlementCard c = card(id, admin);
    BusinessTerm t = inUse(c);
    if (t.tenant() == null) {
      return c;
    }
    SemanticModel model = semantics.current();
    SemanticModel next = model.toBuilder().putTerm(t.shared()).build();
    // 只说明不能共用，不透露其他租户的用词和问句。
    if (TermConflicts.takenElsewhere(model, t) || !check.othersHold(model, next, admin)) {
      throw new BiException(ErrorCode.CONFLICT, "这个词会影响其他租户的问题，不能设为共用");
    }
    semantics.update(b -> {
      requireUnchanged(model);
      return b.putTerm(t.shared());
    });
    return c;
  }

  private BusinessTerm inUse(SettlementCard c) {
    return semantics
        .current()
        .term(c.id())
        .orElseThrow(() -> new BiException(ErrorCode.CONFLICT, "这个词没有在使用，请刷新"));
  }

  private SettlementCard draft(SettlementCard c, Scope steward) {
    String caliber = calibers.draft(steward, condition(c.proposal()), c.title());
    try {
      return replace(c, c.drafted(caliber, steward.userId(), now()));
    } catch (BiException e) {
      calibers.discard(steward, caliber);
      throw e;
    }
  }

  private static CaliberProposals.Condition condition(Map<String, Object> proposal) {
    return new CaliberProposals.Condition(
        String.valueOf(proposal.get("metric")),
        String.valueOf(proposal.get("dimension")),
        String.valueOf(proposal.get("op")),
        String.valueOf(proposal.get("value")));
  }

  // ------------------------------------------------------------------ internals

  /** A card under metric review, brought up to what the review decided. */
  private SettlementCard settled(SettlementCard c) {
    String caliber = c.caliber();
    if (c.status() != CardStatus.VERIFYING || caliber == null) {
      return c;
    }
    CardStatus next =
        switch (calibers.progress(caliber)) {
          case OPEN -> CardStatus.VERIFYING;
          case ADOPTED -> CardStatus.ACTIVE;
          case DROPPED -> CardStatus.REJECTED;
        };
    if (next == CardStatus.VERIFYING) {
      return c;
    }
    SettlementCard done = c.decided(next, c.reviewedBy(), c.reviewNote(), now());
    return store.update(done, c) ? done : store.find(c.id()).orElse(done);
  }

  private SettlementCard pending(String id, Scope scope) {
    SettlementCard c = card(id, scope);
    if (c.status() == CardStatus.VERIFYING) {
      throw new BiException(ErrorCode.CONFLICT, "这项口径修改已进入指标评审，请在指标目录中处理");
    }
    if (c.status() != CardStatus.PENDING) {
      throw new BiException(ErrorCode.CONFLICT, "这张卡片已经处理过，请刷新");
    }
    return c;
  }

  private SettlementCard replace(SettlementCard from, SettlementCard to) {
    if (!store.update(to, from)) {
      throw new BiException(ErrorCode.CONFLICT, "这张卡片刚被别人处理过，请刷新后重试");
    }
    return to;
  }

  private static @Nullable String note(@Nullable String note) {
    String n = note == null ? "" : note.strip();
    if (n.length() > MAX_NOTE) {
      throw new BiException(ErrorCode.INVALID_REQUEST, "说明最多 " + MAX_NOTE + " 字");
    }
    return n.isEmpty() ? null : n;
  }

  /** Now, to the millisecond, so stored times compare equal when read back. */
  private Instant now() {
    return clock.instant().truncatedTo(ChronoUnit.MILLIS);
  }

  static void requireSteward(Scope scope) {
    if (!scope.hasRole(Scope.DATA_STEWARD) && !scope.isAdmin()) {
      throw new BiException(ErrorCode.PERMISSION_DENIED, "只有数据管理员可以处理沉淀卡片");
    }
  }
}
