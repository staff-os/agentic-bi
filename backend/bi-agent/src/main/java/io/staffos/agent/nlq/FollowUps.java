package io.staffos.agent.nlq;

import io.staffos.agent.nlq.RuleBasedQuestionParser.Mentions;
import io.staffos.common.Scope;
import io.staffos.semantic.model.SemanticModel;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/** Combines a follow-up with the previous answer's conditions. */
final class FollowUps {
  private static final Pattern ADD_DIMS = Pattern.compile("(再|同时|也)按");
  private static final Pattern ADD_METRICS = Pattern.compile("(也|同时)再?(看|加)|再加|再看看|再看一下|一起看");
  private static final Pattern MORE_LIMITS = Pattern.compile("(再|也|同时|并且)");
  private static final Pattern TAKE_AWAY = Pattern.compile("去掉|去除|不看|不要");

  private static final Pattern OTHER_END = Pattern.compile("最[高多大好低少小差]");

  private FollowUps() {}

  static ParseOutcome merge(
      String question, Mentions m, QuestionFrame prev, SemanticModel model, Scope scope) {
    Matcher end = OTHER_END.matcher(m.said().conditions().rest());
    boolean turned = m.top() == null && end.find();
    if (turned && prev.extra().ranked() != null) {
      return new ParseOutcome.Clarify(
          "上一个问题按变化排名，「" + end.group() + "」可能指变化最小，也可能指方向相反。请把完整问题再说一遍。",
          "replace",
          question,
          List.of());
    }
    List<String> metrics = metrics(question, m, prev);
    Unsupported.Asked said = m.said();
    Map<String, List<String>> filters = new LinkedHashMap<>(prev.filters());
    Map<String, List<String>> excluded = new LinkedHashMap<>(prev.excluded());
    Set<String> dims = groups(question, m, prev, filters, excluded);
    TimePhrases.Range range = m.range() != null ? m.range() : TimePhrases.Range.of(prev);
    if (turned && dims.isEmpty()) {
      return new ParseOutcome.Clarify(
          "「" + end.group() + "」需要按一个分组比较，例如“各城市”。请补充后重试。", "replace", question, List.of());
    }
    Extra extra = ExtraRules.carried(question, prev, m.extra(), metrics, filters, m.noLimit());
    if (extra == null) {
      return new ParseOutcome.Clarify(
          "上一个问题带有组合条件，只改其中一部分会改变含义。请把完整问题再说一遍。", "replace", question, List.of());
    }
    boolean listed = extra.detail() != null;
    if (listed) {
      // 逐条列出时不再分组、对比或排名。
      dims.clear();
    }
    String grain = grain(m, prev, range, extra);
    Rank rank = rank(m, prev, turned ? end.group() : null, extra);
    QuestionFrame frame =
        new QuestionFrame(
            metrics,
            List.copyOf(dims),
            filters,
            excluded,
            dims.isEmpty() && grain == null ? List.of() : limits(question, m, prev, metrics),
            range == null ? null : range.dates(),
            range == null ? null : range.relative(),
            range == null ? null : range.n(),
            grain,
            listed ? null : comparison(m, prev, range),
            listed ? null : said.calc().after(prev.calc()),
            rank.top(),
            (rank.top() != null || extra.ranked() != null) && rank.ascending(),
            List.of(),
            extra);
    return checked(question, m, prev, frame, model, scope);
  }

  /** 组合条件和计算方式在新条件下仍然成立时才查询。 */
  private static ParseOutcome checked(
      String question,
      Mentions m,
      QuestionFrame prev,
      QuestionFrame merged,
      SemanticModel model,
      Scope scope) {
    Unsupported.Asked said = m.said();
    ParseOutcome settled = ExtraRules.settle(question, merged.extra(), merged, said, model, scope);
    if (!(settled instanceof ParseOutcome.Understood extended)) {
      return settled;
    }
    QuestionFrame frame = extended.frame();
    ParseOutcome.Clarify wrong = Calculations.check(question, frame, said.calc(), model, scope);
    if (wrong != null && (merged.extra().detail() != null || said.calc().calc() == null)) {
      // 沿用的占比或日均在新条件下没有意义，回到指标本身。
      frame = frame.calculated(null);
      wrong = Calculations.check(question, frame, said.calc(), model, scope);
    }
    if (wrong != null) {
      return wrong;
    }
    frame = frame.withUnderstood(FrameText.understood(frame, model));
    return new ParseOutcome.Understood(
        frame.toQuery(), frame, "rule", difference(prev, frame, model));
  }

  /** 沿用上一轮的筛选和分组，改掉这一轮说到的部分。 */
  private static Set<String> groups(
      String question,
      Mentions m,
      QuestionFrame prev,
      Map<String, List<String>> filters,
      Map<String, List<String>> excluded) {
    Set<String> dims = new LinkedHashSet<>(prev.dimensions());
    m.said()
        .conditions()
        .excluded()
        .forEach((d, values) -> exclude(question, d, values, filters, excluded));
    m.filters()
        .forEach((d, values) -> {
          filters.put(d, values);
          excluded.remove(d);
          if (!m.groupHint()) {
            dims.remove(d);
          }
        });
    if (!m.dims().isEmpty()) {
      if (!ADD_DIMS.matcher(question).find()) {
        dims.clear();
      }
      dims.addAll(m.dims());
    }
    m.dropFilters().forEach(filters::remove);
    m.dropFilters().forEach(excluded::remove);
    m.dropDims().forEach(dims::remove);
    return dims;
  }

  private static @Nullable String grain(
      Mentions m, QuestionFrame prev, TimePhrases.@Nullable Range range, Extra extra) {
    String said = TimePhrases.grain(m.said().plain(), range);
    if (prev.extra().streak() != null && extra.streak() == null) {
      return said;
    }
    if (extra.detail() != null) {
      return null;
    }
    // 日均不能再按时间拆分，以刚说的为准。
    return said != null || QuestionFrame.DAILY.equals(m.said().calc().calc()) ? said : prev.grain();
  }

  private record Rank(@Nullable Integer top, boolean ascending) {}

  /**
   * @param end 「最少的呢」这样换到排名另一端的词
   */
  private static Rank rank(Mentions m, QuestionFrame prev, @Nullable String end, Extra extra) {
    if (extra.detail() != null || prev.extra().ranked() != null && extra.ranked() == null) {
      return new Rank(m.top(), m.ascending());
    }
    boolean kept = m.top() == null && !m.noTop();
    Rank rank = kept ? new Rank(prev.top(), prev.ascending()) : new Rank(m.top(), m.ascending());
    if (end == null) {
      return rank;
    }
    boolean ascending = end.matches("最[低少小差]");
    return rank.top() == null
        ? new Rank(Integer.valueOf(10), ascending)
        : new Rank(rank.top(), ascending);
  }

  /** The metrics of a follow-up: the ones it names, added to the earlier ones when it says so. */
  private static List<String> metrics(String question, Mentions m, QuestionFrame prev) {
    if (m.metrics().isEmpty()) {
      return prev.metrics();
    }
    if (!ADD_METRICS.matcher(question).find()) {
      return m.metrics();
    }
    Set<String> both = new LinkedHashSet<>(prev.metrics());
    both.addAll(m.metrics());
    return List.copyOf(both);
  }

  private static @Nullable String comparison(
      Mentions m, QuestionFrame prev, TimePhrases.@Nullable Range range) {
    if (QuestionFrame.DAILY.equals(m.said().calc().calc())) {
      // 日均不能再对比，以刚说的为准。
      return m.said().compare();
    }
    if (m.noCompare()) {
      return null;
    }
    LocalDate day = m.said().today();
    String said = TimePhrases.compare(m.said().plain(), range, day);
    if (said != null || prev.compare() == null) {
      return said;
    }
    // 换了时间后，环比的上一期也跟着换。没有上一期可比时不再对比。
    return m.range() == null || "yoy".equals(prev.compare())
        ? prev.compare()
        : TimePhrases.previous(range, day);
  }

  /** 去掉华东 first undoes a filter on 华东; anything else leaves the values out. */
  private static void exclude(
      String question,
      String dimension,
      List<String> values,
      Map<String, List<String>> filters,
      Map<String, List<String>> excluded) {
    List<String> chosen = filters.getOrDefault(dimension, List.of());
    List<String> left = chosen.stream().filter(v -> !values.contains(v)).toList();
    filters.remove(dimension);
    if (!left.isEmpty()) {
      filters.put(dimension, left);
      return;
    }
    if (!chosen.isEmpty() && TAKE_AWAY.matcher(question).find()) {
      return;
    }
    Set<String> all = new LinkedHashSet<>();
    if (MORE_LIMITS.matcher(question).find()) {
      all.addAll(excluded.getOrDefault(dimension, List.of()));
    }
    all.addAll(values);
    excluded.put(dimension, List.copyOf(all));
  }

  private static List<Threshold> limits(
      String question, Mentions m, QuestionFrame prev, List<String> metrics) {
    List<Threshold> said = m.said().conditions().thresholds();
    List<Threshold> out = new ArrayList<>();
    if (!m.noLimit() && (said.isEmpty() || MORE_LIMITS.matcher(question).find())) {
      out.addAll(prev.thresholds());
    }
    out.addAll(said);
    return out.stream().filter(t -> metrics.contains(t.metric())).distinct().toList();
  }

  /** What the follow-up kept, brought and took away, as condition labels. */
  static ParseOutcome.FollowUp difference(
      QuestionFrame prev, QuestionFrame next, SemanticModel model) {
    List<String> before =
        FrameText.conditions(prev, model).stream().map(FrameText.Condition::label).toList();
    List<String> after =
        FrameText.conditions(next, model).stream().map(FrameText.Condition::label).toList();
    return new ParseOutcome.FollowUp(
        after.stream().filter(before::contains).toList(),
        after.stream().filter(x -> !before.contains(x)).toList(),
        before.stream().filter(x -> !after.contains(x)).toList());
  }
}
