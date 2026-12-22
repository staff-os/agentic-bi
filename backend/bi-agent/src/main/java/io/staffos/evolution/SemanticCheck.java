package io.staffos.evolution;

import io.staffos.agent.event.EventType;
import io.staffos.agent.event.SessionEventStore;
import io.staffos.agent.memory.AnswerFeedback;
import io.staffos.agent.memory.AnswerFeedbackStore;
import io.staffos.agent.nlq.FrameText;
import io.staffos.agent.nlq.ParseOutcome;
import io.staffos.agent.nlq.QuestionFrame;
import io.staffos.agent.nlq.RuleBasedQuestionParser;
import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.common.Scope;
import io.staffos.evolution.CheckReport.Case;
import io.staffos.query.QueryService;
import io.staffos.query.compile.CompiledQuery;
import io.staffos.query.protocol.SemanticQuery;
import io.staffos.query.protocol.TimeSpec;
import io.staffos.query.time.ResolvedTime;
import io.staffos.semantic.model.Enums.VerifiedQueryStatus;
import io.staffos.semantic.model.SemanticModel;
import io.staffos.semantic.model.VerifiedQuery;
import io.staffos.semantic.service.SemanticSearch;
import java.time.Clock;
import java.time.DayOfWeek;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.IsoFields;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import tools.jackson.databind.json.JsonMapper;

/**
 * Reads known questions under the current and a candidate semantic model and compares. It parses
 * with the rule engine and compiles; it never fetches data, calls a model or writes to a
 * conversation, so the same question always gives the same verdict.
 *
 * <p>Questions with a known right reading are the verified ones and answers users rated up. One of
 * them turning wrong blocks the change. Other tenants share the catalog, so their verified
 * questions are read too, but all that is said about them is that one would break.
 */
public final class SemanticCheck {
  /** Fewer questions than this containing the new words say little about them. */
  static final int MIN_COVERING = 3;

  /** Cases listed in a report. */
  static final int MAX_CASES = 20;

  static final Duration RECENT = Duration.ofDays(30);
  private static final int MAX_RATED = 100;
  private static final int MAX_ASKED = 300;
  private static final Duration BUDGET = Duration.ofSeconds(20);

  private final QueryService queries;
  private final AnswerFeedbackStore feedback;
  private final SessionEventStore events;
  private final AskedQuestions asked;
  private final Clock clock;
  private final RuleBasedQuestionParser rules;
  private final JsonMapper json = JsonMapper.builder().build();

  public SemanticCheck(
      QueryService queries,
      AnswerFeedbackStore feedback,
      SessionEventStore events,
      AskedQuestions asked,
      Clock clock) {
    this.queries = queries;
    this.feedback = feedback;
    this.events = events;
    this.asked = asked;
    this.clock = clock;
    this.rules = new RuleBasedQuestionParser(queries::today);
  }

  /** A question with the query known to be right for it; {@code verified} when it has an entry. */
  private record Known(String question, SemanticQuery query, @Nullable VerifiedQuery verified) {}

  /**
   * How a question is understood.
   *
   * @param print equal for equal queries, whatever their wording; null when it is not answered
   * @param text the understanding in words
   */
  private record Reading(@Nullable String print, String text) {
    boolean same(Reading other) {
      return print == null || other.print == null
          ? print == null && other.print == null
          : print.equals(other.print);
    }
  }

  private enum Verdict {
    KEPT,
    FIXED,
    CHANGED,
    BROKEN
  }

  /**
   * Compares {@code before} with {@code after}.
   *
   * @param words the words the change is about
   * @param source the message that led to the change; a question with these words does not count as
   *     evidence for it
   */
  public CheckReport run(
      SemanticModel before,
      SemanticModel after,
      String words,
      @Nullable String source,
      Scope steward) {
    Instant deadline = Instant.now().plus(BUDGET);
    Tally t = new Tally(words);
    compareKnown(before, after, source, steward, deadline, t);
    compareAsked(before, after, source, steward, deadline, t);
    boolean shared = othersHold(before, after, steward, deadline);
    return new CheckReport(
        before.version(),
        t.blockers(shared),
        t.warnings(),
        t.total,
        t.covering,
        t.fixed,
        head(t.broken),
        head(t.changed),
        clock.instant());
  }

  /** What the questions add up to. */
  private static final class Tally {
    private final String words;
    private final List<Case> broken = new ArrayList<>();
    private final List<Case> changed = new ArrayList<>();
    private int hiddenBroken;
    private int hiddenChanged;
    private int total;
    private int covering;
    private int fixed;
    private int recent;
    private int moved;

    Tally(String words) {
      this.words = words;
    }

    void cover(String question) {
      if (question.toLowerCase(Locale.ROOT).contains(words.toLowerCase(Locale.ROOT))) {
        covering++;
      }
    }

    /** Counts a verdict; {@code shown} is null when the steward may not see the question. */
    void add(Verdict v, @Nullable Case shown) {
      if (v == Verdict.FIXED) {
        fixed++;
      } else if (v == Verdict.BROKEN && shown != null) {
        broken.add(shown);
      } else if (v == Verdict.BROKEN) {
        hiddenBroken++;
      } else if (v == Verdict.CHANGED && shown != null) {
        changed.add(shown);
      } else if (v == Verdict.CHANGED) {
        hiddenChanged++;
      }
    }

    List<String> blockers(boolean sharedHold) {
      List<String> out = new ArrayList<>();
      int bad = broken.size() + hiddenBroken;
      if (bad > 0) {
        String hidden = hiddenBroken == 0 ? "" : "，其中 " + hiddenBroken + " 道你无权查看";
        out.add(bad + " 道原本理解正确的问题会变错" + hidden);
      }
      if (!sharedHold) {
        out.add("共享检查未通过，请联系平台管理员");
      }
      return out;
    }

    List<String> warnings() {
      List<String> out = new ArrayList<>();
      int unsure = changed.size() + hiddenChanged;
      if (unsure > 0) {
        out.add(unsure + " 道问题的理解会改变，无法自动判断对错");
      }
      if (moved > 0) {
        out.add("近 30 天的 " + recent + " 个提问中，有 " + moved + " 个的理解会改变");
      }
      if (covering == 0) {
        out.add("没有已知问题包含「" + words + "」，检查结果参考价值有限");
      } else if (covering < MIN_COVERING) {
        out.add("只有 " + covering + " 道已知问题包含「" + words + "」，检查结果参考价值有限");
      }
      return out;
    }
  }

  private void compareKnown(
      SemanticModel before,
      SemanticModel after,
      @Nullable String source,
      Scope steward,
      Instant deadline,
      Tally t) {
    // 只试编译不取数。用不受业务域限制的身份，避免漏掉评审人看不到的问题；这类问题只计数，不展示。
    Scope all = everything(steward.tenant(), steward);
    for (Known k : known(before, steward)) {
      requireTime(deadline);
      if (source != null && k.question().strip().equals(source.strip())) {
        continue;
      }
      t.total++;
      t.cover(k.question());
      Reading b = read(k.question(), before, all);
      Reading a = read(k.question(), after, all);
      t.add(
          judge(k, b, a, before, after, all),
          visible(k, before, steward) ? new Case(k.question(), b.text(), a.text()) : null);
    }
  }

  /** Recent questions nobody judged: only how many are read differently. */
  private void compareAsked(
      SemanticModel before,
      SemanticModel after,
      @Nullable String source,
      Scope steward,
      Instant deadline,
      Tally t) {
    Scope all = everything(steward.tenant(), steward);
    for (String q : asked.since(steward.tenant(), clock.instant().minus(RECENT), MAX_ASKED)) {
      requireTime(deadline);
      if (q.equals(source)) {
        continue;
      }
      t.recent++;
      t.cover(q);
      if (!read(q, before, all).same(read(q, after, all))) {
        t.moved++;
      }
    }
  }

  // ------------------------------------------------------------------ comparing

  private Verdict judge(
      Known k,
      Reading before,
      Reading after,
      SemanticModel oldModel,
      SemanticModel newModel,
      Scope scope) {
    String right = print(k.query(), oldModel, scope);
    String stillRight = print(k.query(), newModel, scope);
    if (right != null && stillRight == null) {
      return Verdict.BROKEN;
    }
    VerifiedQuery entry = k.verified();
    // 已验证问句由保存的查询作答。新名称可能让它先进入澄清，从而不再命中。
    if (entry != null
        && entry.status() == VerifiedQueryStatus.ACTIVE
        && hits(entry, oldModel, scope)
        && !hits(entry, newModel, scope)) {
      return Verdict.BROKEN;
    }
    boolean was = right != null && right.equals(before.print());
    boolean is = stillRight != null && stillRight.equals(after.print());
    if (was) {
      return is ? Verdict.KEPT : Verdict.BROKEN;
    }
    if (is) {
      return Verdict.FIXED;
    }
    return before.same(after) ? Verdict.KEPT : Verdict.CHANGED;
  }

  /** Whether every verified question of the other tenants reads as before. */
  private boolean othersHold(
      SemanticModel before, SemanticModel after, Scope steward, Instant deadline) {
    for (VerifiedQuery q : before.verifiedQueries()) {
      String tenant = q.tenant();
      if (tenant == null || tenant.equals(steward.tenant()) || q.disabled()) {
        continue;
      }
      requireTime(deadline);
      Scope all = everything(tenant, steward);
      SemanticQuery query = parse(q.query());
      if (query == null) {
        continue;
      }
      Known k = new Known(q.question(), query, q);
      Verdict v =
          judge(
              k,
              read(k.question(), before, all),
              read(k.question(), after, all),
              before,
              after,
              all);
      if (v == Verdict.BROKEN) {
        return false;
      }
    }
    return true;
  }

  private boolean hits(VerifiedQuery entry, SemanticModel model, Scope scope) {
    return outcome(() -> rules.parse(entry.question(), model, scope))
            instanceof ParseOutcome.Understood u
        && u.source().equals("verified:" + entry.id());
  }

  /** Reads a question on its own words, never through a verified entry. */
  private Reading read(String question, SemanticModel model, Scope scope) {
    ParseOutcome o = outcome(() -> rules.frame(question, model, scope));
    if (o instanceof ParseOutcome.Clarify c) {
      return new Reading(null, "先询问：" + c.question());
    }
    if (o instanceof ParseOutcome.Understood u) {
      String print = print(u.query(), model, scope);
      return new Reading(print, print == null ? "无法回答" : words(u.frame(), model));
    }
    return new Reading(null, "无法回答");
  }

  private static @Nullable ParseOutcome outcome(java.util.function.Supplier<ParseOutcome> parse) {
    try {
      return parse.get();
    } catch (BiException e) {
      return null;
    }
  }

  /**
   * What decides the figures: the compiler's fingerprint, where relative periods are dates and
   * names are calibers, without the sorting, totals and period column that only change the display.
   */
  private @Nullable String print(SemanticQuery q, SemanticModel model, Scope scope) {
    try {
      CompiledQuery full = queries.compile(q, model, scope);
      SemanticQuery core = core(q, full.resolvedTime());
      return core.equals(q)
          ? full.fingerprint()
          : queries.compile(core, model, scope).fingerprint();
    } catch (BiException e) {
      return null;
    }
  }

  /** The query without what only changes its display. Sorting matters once rows are cut off. */
  private static SemanticQuery core(SemanticQuery q, @Nullable ResolvedTime days) {
    TimeSpec t = q.time();
    String grain = t == null ? null : t.grain();
    if (t != null && grain != null && days != null && onePeriod(grain, days)) {
      t = new TimeSpec(t.field(), null, t.range(), t.compare(), t.timezone(), t.calendar());
    }
    return new SemanticQuery(
        q.version(),
        q.dataset(),
        q.metrics(),
        q.derived(),
        q.dimensions(),
        q.filters(),
        q.having(),
        t,
        q.limit() == null ? List.of() : q.orderBy(),
        q.limit(),
        null);
  }

  /** Whether the days fall into one week, month and so on, so that the grain adds one constant. */
  private static boolean onePeriod(String grain, ResolvedTime days) {
    LocalDate a = days.start();
    LocalDate b = days.end();
    boolean year = a.getYear() == b.getYear();
    return switch (grain) {
      case "day" -> a.equals(b);
      case "week" -> a.with(DayOfWeek.MONDAY).equals(b.with(DayOfWeek.MONDAY));
      case "month" -> year && a.getMonth() == b.getMonth();
      case "quarter" ->
          year && a.get(IsoFields.QUARTER_OF_YEAR) == b.get(IsoFields.QUARTER_OF_YEAR);
      case "year" -> year;
      default -> false;
    };
  }

  private static String words(QuestionFrame frame, SemanticModel model) {
    return String.join(
        "、", FrameText.conditions(frame, model).stream().map(FrameText.Condition::label).toList());
  }

  // ------------------------------------------------------------------ questions

  private List<Known> known(SemanticModel model, Scope steward) {
    List<Known> out = new ArrayList<>();
    for (VerifiedQuery q : model.verifiedQueries(steward.tenant())) {
      SemanticQuery query = q.disabled() ? null : parse(q.query());
      if (query != null) {
        out.add(new Known(q.question(), query, q));
      }
    }
    Instant since = clock.instant().minus(RECENT);
    for (AnswerFeedback f : feedback.recent(steward.tenant(), "up", since, MAX_RATED)) {
      events
          .find(f.sessionId(), f.seq())
          .filter(e -> EventType.ANSWER.equals(e.type()))
          .map(e -> e.payload().get("query"))
          .map(q -> parse(json.writeValueAsString(q)))
          .ifPresent(q -> out.add(new Known(f.standalone(), q, null)));
    }
    return out;
  }

  private @Nullable SemanticQuery parse(String text) {
    try {
      return queries.parser().parse(text);
    } catch (BiException e) {
      return null;
    }
  }

  /** Whether the steward may see a question, judged by the metrics it asks for. */
  private static boolean visible(Known k, SemanticModel model, Scope scope) {
    VerifiedQuery entry = k.verified();
    List<String> metrics =
        entry != null
            ? entry.metrics()
            : k.query().metrics().stream().map(SemanticQuery.MetricRef::metric).toList();
    return metrics.stream()
        .map(m -> model.metric(m).orElse(null))
        .allMatch(m -> m != null && SemanticSearch.visible(model, m.domain(), scope));
  }

  private static Scope everything(String tenant, Scope of) {
    return new Scope(tenant, of.workspace(), of.userId(), Set.of(Scope.ADMIN), Map.of(), 3);
  }

  private static List<Case> head(List<Case> cases) {
    return cases.subList(0, Math.min(MAX_CASES, cases.size()));
  }

  private static void requireTime(Instant deadline) {
    if (Instant.now().isAfter(deadline)) {
      throw new BiException(ErrorCode.QUERY_TIMEOUT, "检查用时过长，请稍后重试");
    }
  }
}
