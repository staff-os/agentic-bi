package io.staffos.agent.nlq;

import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.common.Scope;
import io.staffos.query.protocol.SemanticQuery;
import io.staffos.semantic.model.Dimension;
import io.staffos.semantic.model.SemanticModel;
import io.staffos.semantic.service.SemanticSearch;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;

/**
 * What to offer when the metrics and dimensions of a question cannot be combined: why, and whole
 * questions that can be asked instead. Each one is kept only if it reads back to the intended
 * conditions and the engine can answer it for this user, so nothing is dropped silently.
 */
public final class Alternatives {
  /** At most this many questions. */
  static final int MAX = 4;

  private static final int MAX_SPLITS = 2;

  /** Longest question a clarification choice may carry. */
  static final int MAX_LENGTH = 200;

  private final RuleBasedQuestionParser rules;

  public Alternatives(RuleBasedQuestionParser rules) {
    this.rules = rules;
  }

  /**
   * Why a question cannot be answered and what to ask instead.
   *
   * @param reason the reason, without closing punctuation
   * @param questions complete questions; empty when there is nothing safe to offer
   */
  public record Advice(String reason, List<String> questions) {
    public Advice {
      questions = io.staffos.common.Copies.list(questions);
    }
  }

  /**
   * The advice as a clarification whose options replace the whole message.
   *
   * @param message the user's words
   * @throws BiException with the reason when there is nothing safe to offer
   */
  public ParseOutcome.Clarify clarify(
      String message,
      ParseOutcome.Understood asked,
      SemanticModel model,
      SemanticModel allowed,
      Scope scope,
      Predicate<QuestionFrame> answerable) {
    Advice advice = advise(asked.query(), asked.frame(), model, allowed, scope, answerable);
    if (advice.questions().isEmpty()) {
      throw new BiException(ErrorCode.INCOMPATIBLE_GRAIN, advice.reason() + "，请调整指标、分组或筛选条件后重新提问");
    }
    List<ParseOutcome.Clarify.Option> options =
        advice.questions().stream().map(q -> new ParseOutcome.Clarify.Option(q, q)).toList();
    return new ParseOutcome.Clarify(advice.reason() + "，可以改为：", "replace", message, options);
  }

  /**
   * The advice for a query that failed as incompatible.
   *
   * @param frame the query's frame
   * @param model the whole model, for names and coverage
   * @param allowed the model the question is limited to; only its dimensions are offered
   * @param answerable whether the engine can answer a frame for this user
   */
  public Advice advise(
      SemanticQuery query,
      QuestionFrame frame,
      SemanticModel model,
      SemanticModel allowed,
      Scope scope,
      Predicate<QuestionFrame> answerable) {
    Map<String, Set<String>> missing = new LinkedHashMap<>();
    for (String metric : frame.metrics()) {
      Set<String> dims = new LinkedHashSet<>(frame.dimensions());
      dims.addAll(frame.filtered());
      dims.removeIf(d -> covers(model, metric, d));
      missing.put(metric, dims);
    }
    String reason = reason(frame, missing, model);
    if (!frame.expresses(query)) {
      return new Advice(reason, List.of());
    }
    Set<String> questions = new LinkedHashSet<>();
    for (QuestionFrame f : candidates(frame, missing, model, allowed, scope, answerable)) {
      String text = FrameText.standalone(f, model);
      if (questions.size() < MAX
          && text.length() <= MAX_LENGTH
          && readsBack(text, f, allowed, scope)) {
        questions.add(text);
      }
    }
    return new Advice(reason, List.copyOf(questions));
  }

  /**
   * What to ask instead of a question whose figures a usage rule keeps back: the same question
   * without one or all of its splits and filters.
   *
   * @param message the user's words
   * @param why the refusal; thrown when there is nothing to offer
   */
  public ParseOutcome.Clarify without(
      String message,
      QuestionFrame frame,
      SemanticModel model,
      Scope scope,
      BiException why,
      Predicate<QuestionFrame> answerable) {
    List<ParseOutcome.Clarify.Option> options =
        broader(frame, model, scope, answerable).stream()
            .map(q -> new ParseOutcome.Clarify.Option(q, q))
            .toList();
    if (options.isEmpty()) {
      throw why;
    }
    return new ParseOutcome.Clarify(why.getMessage() + "。可以改为：", "replace", message, options);
  }

  private List<String> broader(
      QuestionFrame frame, SemanticModel model, Scope scope, Predicate<QuestionFrame> answerable) {
    Set<String> used = new LinkedHashSet<>(frame.dimensions());
    used.addAll(frame.filtered());
    List<Set<String>> drops = new ArrayList<>();
    used.forEach(d -> drops.add(Set.of(d)));
    drops.add(used);
    Set<String> questions = new LinkedHashSet<>();
    for (Set<String> gone : drops) {
      QuestionFrame f = without(frame, frame.metrics(), gone);
      String text = FrameText.standalone(f, model);
      if (!gone.isEmpty()
          && questions.size() < MAX
          && text.length() <= MAX_LENGTH
          && answerable.test(f)
          && readsBack(text, f, model, scope)) {
        questions.add(text);
      }
    }
    return List.copyOf(questions);
  }

  /** Which of several things a name in a query stands for. */
  public static ParseOutcome.Clarify meanings(BiException e) {
    String field = String.valueOf(e.details().get("field"));
    List<ParseOutcome.Clarify.Option> options = new ArrayList<>();
    if (e.details().get("candidates") instanceof List<?> list) {
      for (Object c : list) {
        if (c instanceof Map<?, ?> m) {
          String name = String.valueOf(m.get("name"));
          options.add(new ParseOutcome.Clarify.Option(name, name));
        }
      }
    }
    return new ParseOutcome.Clarify("「" + field + "」有多种含义，你指的是哪一个？", "replace", field, options);
  }

  private static List<QuestionFrame> candidates(
      QuestionFrame frame,
      Map<String, Set<String>> missing,
      SemanticModel model,
      SemanticModel allowed,
      Scope scope,
      Predicate<QuestionFrame> answerable) {
    Set<String> gone = new LinkedHashSet<>();
    missing.values().forEach(gone::addAll);
    // 缺少相同维度的指标可以继续一起查询，完全支持原条件的一组排在最前。
    Map<Set<String>, List<String>> groups = new LinkedHashMap<>();
    groups.put(Set.of(), new ArrayList<>());
    missing.forEach((m, dims) -> groups.computeIfAbsent(dims, k -> new ArrayList<>()).add(m));
    groups.values().removeIf(List::isEmpty);
    List<QuestionFrame> out = new ArrayList<>();
    if (!gone.isEmpty()) {
      QuestionFrame rest = without(frame, frame.metrics(), gone);
      boolean splitLost = !frame.dimensions().isEmpty() && rest.dimensions().isEmpty();
      if (splitLost) {
        shared(frame, gone, model, allowed, scope).stream()
            .map(d -> splitBy(rest, d, frame))
            .filter(answerable)
            .limit(MAX_SPLITS)
            .forEach(out::add);
      }
      if ((!splitLost || groups.size() == 1) && answerable.test(rest)) {
        out.add(rest);
      }
    }
    groups.forEach((dims, metrics) -> {
      QuestionFrame together = without(frame, metrics, dims);
      if (answerable.test(together)) {
        out.add(together);
      } else if (metrics.size() > 1) {
        metrics.stream()
            .map(m -> without(frame, List.of(m), dims))
            .filter(answerable)
            .forEach(out::add);
      }
    });
    return out;
  }

  /** Dimensions every metric has: levels above a missing one first, then the other top levels. */
  private static List<String> shared(
      QuestionFrame frame,
      Set<String> gone,
      SemanticModel model,
      SemanticModel allowed,
      Scope scope) {
    Set<String> above = new LinkedHashSet<>();
    for (String d : gone) {
      String parent = model.dimension(d).map(Dimension::parent).orElse(null);
      while (parent != null && above.add(parent)) {
        parent = model.dimension(parent).map(Dimension::parent).orElse(null);
      }
    }
    return allowed.dimensions().stream()
        .filter(d -> SemanticSearch.visible(model, d.domain(), scope))
        .filter(d -> !frame.filtered().contains(d.key()))
        .filter(d -> frame.metrics().stream().allMatch(m -> covers(model, m, d.key())))
        .sorted(
            Comparator.comparingInt(d -> above.contains(d.key()) ? 0 : d.parent() == null ? 1 : 2))
        .map(Dimension::key)
        .toList();
  }

  private static boolean covers(SemanticModel model, String metric, String dimension) {
    return model.datasetsOf(metric).stream()
        .allMatch(k -> model.dataset(k).flatMap(ds -> ds.fieldForDimension(dimension)).isPresent());
  }

  static QuestionFrame without(QuestionFrame f, List<String> metrics, Set<String> gone) {
    List<String> dims = f.dimensions().stream().filter(d -> !gone.contains(d)).toList();
    Map<String, List<String>> filters = new LinkedHashMap<>(f.filters());
    filters.keySet().removeAll(gone);
    Map<String, List<String>> excluded = new LinkedHashMap<>(f.excluded());
    excluded.keySet().removeAll(gone);
    // 没有分组时排名没有意义，避免改问后仍带「前 N 名」。
    boolean ranked = !dims.isEmpty() || f.dimensions().isEmpty();
    return f.with(metrics, dims, filters, excluded)
        .ranked(ranked ? f.top() : null, ranked && f.ascending());
  }

  /** The figures split by another dimension, keeping the original ranking and limits. */
  private static QuestionFrame splitBy(QuestionFrame rest, String dimension, QuestionFrame asked) {
    return asked
        .with(asked.metrics(), List.of(dimension), rest.filters(), rest.excluded())
        .ranked(asked.top(), asked.ascending());
  }

  /** 指标和分组的先后只影响列顺序。排名按首个指标计算，因此带排名时首个指标也要一致。 */
  private boolean readsBack(String text, QuestionFrame f, SemanticModel model, Scope scope) {
    if (!(rules.frame(text, model, scope) instanceof ParseOutcome.Understood u)) {
      return false;
    }
    return same(u.frame(), f);
  }

  /** Whether two frames ask for the same figures. */
  static boolean same(QuestionFrame read, QuestionFrame f) {
    return Set.copyOf(read.metrics()).equals(Set.copyOf(f.metrics()))
        && Set.copyOf(read.dimensions()).equals(Set.copyOf(f.dimensions()))
        && (f.top() == null || read.metrics().getFirst().equals(f.metrics().getFirst()))
        && conditions(read).equals(conditions(f));
  }

  private static Map<String, Object> conditions(QuestionFrame f) {
    Map<String, Object> out = f.toMap();
    out.remove("metrics");
    out.remove("dimensions");
    // 几个数值条件要同时满足，先后没有区别。
    out.put("thresholds", Set.copyOf(f.thresholds()));
    return out;
  }

  private static String reason(
      QuestionFrame frame, Map<String, Set<String>> missing, SemanticModel model) {
    Map<Set<String>, List<String>> byDims = new LinkedHashMap<>();
    missing.forEach((metric, dims) -> {
      if (!dims.isEmpty()) {
        byDims.computeIfAbsent(dims, k -> new ArrayList<>()).add(metric);
      }
    });
    if (!byDims.isEmpty()) {
      List<String> parts = new ArrayList<>();
      byDims.forEach((dims, metrics) ->
          parts.add(
              quoted(metrics.stream().map(m -> FrameText.metricName(model, m)).toList())
                  + "没有"
                  + quoted(dims.stream().map(d -> FrameText.dimName(model, d)).toList())
                  + "维度"));
      return String.join("，", parts);
    }
    String metrics =
        quoted(frame.metrics().stream().map(m -> FrameText.metricName(model, m)).toList());
    long sources =
        frame.metrics().stream()
            .flatMap(m -> model.datasetsOf(m).stream())
            .flatMap(k -> model.dataset(k).stream())
            .map(ds -> ds.dataSource())
            .distinct()
            .count();
    return sources > 1 ? metrics + "来自不同的数据源，不能放在一次查询里" : "所选指标和条件不能放在一次查询里";
  }

  private static String quoted(List<String> names) {
    return "「" + String.join("」「", names) + "」";
  }
}
