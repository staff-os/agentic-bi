package io.staffos.agent.nlq;

import io.staffos.common.BiException;
import io.staffos.common.Scope;
import io.staffos.query.QueryService;
import io.staffos.query.protocol.SemanticQuery;
import io.staffos.query.protocol.SemanticQuery.OrderBy;
import io.staffos.query.result.QueryResult;
import io.staffos.query.time.ResolvedTime;
import io.staffos.semantic.model.SemanticModel;
import java.time.Duration;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.LongSupplier;
import org.jspecify.annotations.Nullable;

/**
 * Why an answer has no figures: the question is asked again without one of its conditions, under
 * the same permissions, to find the condition that leaves nothing. What is said only covers what
 * the user may see, and never whether something is hidden from them.
 */
public final class EmptyAnswers {
  /** At most this many extra queries per answer. */
  static final int MAX_QUERIES = 4;

  /** All extra queries together. */
  static final Duration BUDGET = Duration.ofSeconds(2);

  /** 数据库的超时按整秒计，剩余时间不足一秒时不再试查。 */
  private static final long SHORTEST_MS = 1000;

  /** 数据日期只看最近三年，避免扫描全部历史。 */
  private static final int DAYS = 3 * 366;

  private static final int MAX_VALUES = 5;
  private static final int MAX_QUESTIONS = 3;
  private static final String SEEN = "以上只统计你的数据权限范围内的数据。";

  private final RuleBasedQuestionParser rules;
  private final QueryService queries;
  private final LongSupplier nanos;

  public EmptyAnswers(RuleBasedQuestionParser rules, QueryService queries) {
    this(rules, queries, System::nanoTime);
  }

  /** With a clock of its own, for tests of the time budget. */
  public EmptyAnswers(RuleBasedQuestionParser rules, QueryService queries, LongSupplier nanos) {
    this.rules = rules;
    this.queries = queries;
    this.nanos = nanos;
  }

  /**
   * What to say instead of figures.
   *
   * @param reason the whole answer text; null when nothing certain can be said
   * @param questions complete questions that do have figures
   */
  public record Advice(@Nullable String reason, List<String> questions) {
    static final Advice NONE = new Advice(null, List.of());

    public Advice {
      questions = io.staffos.common.Copies.list(questions);
    }
  }

  /** First and last day with figures; the first is null when there may be earlier ones. */
  private record Days(@Nullable LocalDate first, LocalDate last) {
    String text() {
      return first == null
          ? "最近一天是 " + last
          : first.equals(last) ? "只有 " + last : "从 " + first + " 到 " + last;
    }
  }

  /** The extra queries of one answer. */
  private final class Probes {
    private final Scope scope;
    private final long deadline = nanos.getAsLong() + BUDGET.toNanos();
    private int left = MAX_QUERIES;

    /** Every condition was tried and every query went through. */
    private boolean complete = true;

    Probes(Scope scope) {
      this.scope = scope;
    }

    /** The rows with a figure; null when the query was not run or failed. */
    @Nullable List<Map<String, Object>> rows(SemanticQuery q) {
      long ms = Duration.ofNanos(deadline - nanos.getAsLong()).toMillis();
      if (left == 0 || ms < SHORTEST_MS) {
        complete = false;
        return null;
      }
      left--;
      try {
        QueryResult r = queries.page(within(q, (int) ms), scope);
        List<String> metrics =
            r.columns().stream().filter(c -> "metric".equals(c.role())).map(c -> c.name()).toList();
        return r.rows().stream()
            .filter(row -> metrics.stream().anyMatch(m -> row.get(m) != null))
            .toList();
      } catch (BiException e) {
        // 试查只为说明原因。超时、被拦截或不能执行时，不据此下结论。
        complete = false;
        return null;
      }
    }
  }

  /**
   * Explains an answer without figures.
   *
   * @param asked the question as understood
   * @param r its empty result
   * @param model the whole model, for names
   * @param allowed the model the question is limited to; suggested questions stay inside it
   */
  public Advice explain(
      ParseOutcome.Understood asked,
      QueryResult r,
      SemanticModel model,
      SemanticModel allowed,
      Scope scope) {
    QuestionFrame frame = asked.frame();
    ResolvedTime time = r.lineage().resolvedTime();
    // 已验证的查询可能含有问句表达不了的条件，这时去掉哪一个都说明不了原因。
    if (time == null
        || !frame.expresses(asked.query())
        || !frame.toQuery().metrics().equals(asked.query().metrics())) {
      return Advice.NONE;
    }
    Probes probes = new Probes(scope);
    List<QuestionFrame> better = new ArrayList<>();
    if (!frame.thresholds().isEmpty()) {
      QuestionFrame all =
          frame.limited(List.of()).compared(null).calculated(null).ranked(null, false);
      List<Map<String, Object>> rows = probes.rows(all.toQuery());
      if (rows == null) {
        return Advice.NONE;
      }
      if (!rows.isEmpty()) {
        return new Advice(
            "没有符合数值条件的数据：" + FrameText.limits(frame, model) + "。去掉这个条件后有数据。" + SEEN,
            questions(List.of(frame.limited(List.of())), frame, model, allowed, scope));
      }
    }
    QuestionFrame base = frame.limited(List.of());
    List<String> causes = new ArrayList<>();
    Days days = days(probes, base);
    if (days != null) {
      causes.add(period(frame) + "没有数据，符合其他条件的数据" + days.text());
      better.add(base.dated(latest(time, days)));
    }
    for (String d : base.filtered()) {
      List<String> values = values(probes, base, d);
      if (!values.isEmpty()) {
        String name = FrameText.dimName(model, d);
        causes.add(
            period(frame)
                + "没有「"
                + condition(base, d, name)
                + "」的数据，有数据的"
                + name
                + "是"
                + String.join("、", values.subList(0, Math.min(MAX_VALUES, values.size())))
                + (values.size() > MAX_VALUES ? "等" : ""));
        better.add(Alternatives.without(base, base.metrics(), Set.of(d)));
        values.stream().limit(1).forEach(v -> better.add(only(base, d, v)));
      }
    }
    if (causes.isEmpty()) {
      return nothingAlone(probes, base, model);
    }
    return new Advice(
        "没有查到数据。" + String.join("；", causes) + "。" + SEEN,
        questions(better, frame, model, allowed, scope));
  }

  /** 单独去掉哪个条件都没有数据时，只说明这些指标本身有数据的日期。 */
  private Advice nothingAlone(Probes probes, QuestionFrame base, SemanticModel model) {
    if (!probes.complete) {
      return Advice.NONE;
    }
    Set<String> filtered = base.filtered();
    String metrics =
        String.join("、", base.metrics().stream().map(m -> FrameText.metricName(model, m)).toList());
    if (filtered.isEmpty()) {
      return new Advice("没有查到数据。" + metrics + "最近三年都没有数据。" + SEEN, List.of());
    }
    Days any = days(probes, Alternatives.without(base, base.metrics(), filtered));
    String alone = "没有查到数据。单独去掉时间或任何一个筛选条件，仍然没有数据";
    return new Advice(
        alone + (any == null ? "。" : "。不加筛选时，" + metrics + "的数据" + any.text() + "。") + SEEN,
        List.of());
  }

  /** The days with figures for the metrics and filters of a frame, whatever its period. */
  private @Nullable Days days(Probes probes, QuestionFrame f) {
    LocalDate today = queries.today();
    LocalDate start = today.minusDays(DAYS - 1L);
    QuestionFrame daily = plain(f, List.of()).dated(new Dates(start, today)).grained("day");
    // 从最近一天往前取。行数上限更小时，缺的是较早的日期。
    List<Map<String, Object>> rows =
        probes.rows(sorted(daily.toQuery(), new OrderBy("period", true), DAYS));
    if (rows == null || rows.isEmpty()) {
      return null;
    }
    LocalDate last = day(rows.getFirst());
    LocalDate first = day(rows.getLast());
    return new Days(first.equals(start) ? null : first, last);
  }

  private static LocalDate day(Map<String, Object> row) {
    return LocalDate.parse(String.valueOf(row.get("period")).substring(0, 10));
  }

  /** The values of a dimension that have figures once it no longer filters, the largest first. */
  private List<String> values(Probes probes, QuestionFrame f, String dimension) {
    QuestionFrame free = Alternatives.without(f, f.metrics(), Set.of(dimension));
    SemanticQuery q = plain(free, List.of(dimension)).toQuery();
    List<Map<String, Object>> rows =
        probes.rows(sorted(q, new OrderBy(f.metrics().getFirst(), true), MAX_VALUES + 1));
    return rows == null
        ? List.of()
        : rows.stream()
            .map(row -> row.get(dimension))
            .filter(Objects::nonNull)
            .map(String::valueOf)
            .toList();
  }

  /** Only the metrics, period and filters of a frame, split by the given dimensions. */
  private static QuestionFrame plain(QuestionFrame f, List<String> dimensions) {
    return f.compared(null)
        .calculated(null)
        .grained(null)
        .ranked(null, false)
        .with(f.metrics(), dimensions, f.filters(), f.excluded());
  }

  private static QuestionFrame only(QuestionFrame f, String dimension, String value) {
    QuestionFrame free = Alternatives.without(f, f.metrics(), Set.of(dimension));
    Map<String, List<String>> filters = new LinkedHashMap<>(free.filters());
    filters.put(dimension, List.of(value));
    return f.with(f.metrics(), f.dimensions(), filters, free.excluded())
        .ranked(f.top(), f.ascending());
  }

  /** As many days as were asked for, ending on the last day with figures. */
  private static Dates latest(ResolvedTime asked, Days days) {
    long length = asked.end().toEpochDay() - asked.start().toEpochDay();
    return new Dates(days.last().minusDays(length), days.last());
  }

  private static String period(QuestionFrame f) {
    return Objects.requireNonNullElse(FrameText.period(f), "最近30天");
  }

  private static String condition(QuestionFrame f, String dimension, String name) {
    List<String> in = f.filters().get(dimension);
    List<String> out = f.excluded().get(dimension);
    return name
        + "："
        + (in == null ? "" : String.join("、", in))
        + (in != null && out != null ? "，" : "")
        + (out == null ? "" : "不含" + String.join("、", out));
  }

  private static SemanticQuery sorted(SemanticQuery q, OrderBy by, int limit) {
    return new SemanticQuery(
        q.version(),
        q.dataset(),
        q.metrics(),
        q.derived(),
        q.dimensions(),
        q.filters(),
        q.having(),
        q.time(),
        List.of(by),
        limit,
        q.options());
  }

  private static SemanticQuery within(SemanticQuery q, int ms) {
    return new SemanticQuery(
        q.version(),
        q.dataset(),
        q.metrics(),
        q.derived(),
        q.dimensions(),
        q.filters(),
        q.having(),
        q.time(),
        q.orderBy(),
        q.limit(),
        new SemanticQuery.Options("none", null, "prefer", ms));
  }

  /** Questions the user can send as they are: each reads back to its frame and can be answered. */
  private List<String> questions(
      List<QuestionFrame> frames,
      QuestionFrame asked,
      SemanticModel model,
      SemanticModel allowed,
      Scope scope) {
    Set<String> out = new LinkedHashSet<>();
    for (QuestionFrame f : frames) {
      String text = FrameText.standalone(f, model);
      if (out.size() < MAX_QUESTIONS
          && text.length() <= Alternatives.MAX_LENGTH
          && rules.parse(text, allowed, scope, new Turn(asked, null))
              instanceof ParseOutcome.Understood u
          && Alternatives.same(u.frame(), f)
          && answerable(f, model, scope)) {
        out.add(text);
      }
    }
    return List.copyOf(out);
  }

  private boolean answerable(QuestionFrame f, SemanticModel model, Scope scope) {
    try {
      queries.requireAnswerable(f.toQuery(), model, scope);
      return true;
    } catch (BiException e) {
      return false;
    }
  }
}
