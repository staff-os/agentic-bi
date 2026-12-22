package io.staffos.agent.nlq;

import io.staffos.common.Scope;
import io.staffos.query.protocol.FilterNode;
import io.staffos.query.protocol.SemanticQuery;
import io.staffos.query.protocol.TimeSpec;
import io.staffos.semantic.model.Dimension;
import io.staffos.semantic.model.SemanticModel;
import io.staffos.semantic.service.SemanticSearch;
import io.staffos.semantic.service.SemanticSearch.Hit;
import io.staffos.semantic.service.SemanticSearch.Kind;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;

/**
 * Conditions a question states but a {@link QuestionFrame} cannot hold: calendar dates, two periods
 * at once, exclusions, thresholds and unknown groupings. Leaving one out would show a number for
 * another question, so the user is asked instead.
 */
final class Unsupported {
  private static final String AMOUNT = "[0-9一二两三四五六七八九十百千万亿][0-9.,一二三四五六七八九十百千万亿]*\\s*%?";
  private static final Pattern THRESHOLD =
      Pattern.compile(
          "(?:(超过|大于|高于|多于|不低于|不少于|至少)|(低于|小于|少于|不超过|不高于))\\s*"
              + AMOUNT
              + "[元单件个]?|"
              + AMOUNT
              + "[元单件个]?(?:(以上)|(以下))");
  private static final Pattern BY =
      Pattern.compile("按照?(\\p{IsHan}{2,8}?)(?:维度)?来?(?=看|拆|分|统计|汇总|展示|对比|查看)");

  /** Words after 按 or 各 that do not name a dimension. */
  private static final Pattern NOT_A_GROUP =
      Pattern.compile("^[项种类自位方级]|天|日|周|星期|月|季|年|时间|顺序|排名|趋势|口径|情况|数据|结果|维度|指标");

  private static final int MAX_OPTIONS = 4;

  private Unsupported() {}

  /**
   * The question to ask about the first such condition, or null when there is none.
   *
   * @param metrics the metrics asked for, or the previous answer's for a follow-up
   */
  static ParseOutcome.@Nullable Clarify find(
      String question, List<Hit> hits, List<String> metrics, SemanticModel model, Scope scope) {
    ParseOutcome.Clarify time = time(question);
    if (time != null) {
      return time;
    }
    ParseOutcome.Clarify excluded = exclusion(question, hits);
    if (excluded != null) {
      return excluded;
    }
    ParseOutcome.Clarify threshold = threshold(question, hits);
    return threshold != null ? threshold : group(question, hits, metrics, model, scope);
  }

  /** Whether a model's query states what the rules could not, so its answer may be shown. */
  static boolean stated(String question, SemanticQuery q) {
    TimeSpec time = q.time();
    TimeSpec.TimeRange range = time == null ? null : time.range();
    // 提示词不含今天的日期，没写年份时模型只能猜。
    boolean dated = range != null && range.start() != null && question.matches(".*20\\d{2}.*");
    FilterNode filters = q.filters();
    boolean excludes =
        filters != null
            && filters.leaves().stream().anyMatch(f -> List.of("ne", "not_in").contains(f.op()));
    boolean grouped = !q.dimensions().isEmpty();
    return (time(question) == null || dated)
        && (!EXCLUDING.matcher(question).find() || excludes)
        && (!THRESHOLD.matcher(question).find() || q.having() != null)
        && (unknownGroup(question, List.of()) == null || grouped);
  }

  private static ParseOutcome.@Nullable Clarify time(String question) {
    String phrase = TimePhrases.unsupported(question);
    if (phrase != null) {
      return replace(
          "「" + phrase + "」还不能直接查询，请改选时间范围：",
          phrase,
          TimePhrases.instead(phrase).stream()
              .map(x -> new ParseOutcome.Clarify.Option(x, x))
              .toList());
    }
    String compare = TimePhrases.unsupportedCompare(question);
    if (compare != null) {
      return replace(
          "季度和年度还不能和上一期比较（「" + compare + "」），可以改看同比：",
          compare,
          List.of(new ParseOutcome.Clarify.Option("同比", "同比")));
    }
    List<String> single = TimePhrases.oneRangeEach(question);
    return single.isEmpty()
        ? null
        : replace(
            "一次只能看一个时间范围，你想先看哪一个？",
            question,
            single.stream().map(x -> new ParseOutcome.Clarify.Option(x, x)).toList());
  }

  // ------------------------------------------------------------------ exclusions

  private static final String EXCLUDE = "(?:除了?|除去|除开|不含|不包括|不包含|不算|不要|排除|剔除|扣除|非)";
  private static final Pattern EXCLUDING = Pattern.compile(EXCLUDE);

  private static ParseOutcome.@Nullable Clarify exclusion(String question, List<Hit> hits) {
    for (Hit first : hits) {
      if (first.kind() != Kind.DIMENSION_VALUE) {
        continue;
      }
      String values =
          hits.stream()
              .filter(h -> h.kind() == Kind.DIMENSION_VALUE && h.key().equals(first.key()))
              .map(h -> Pattern.quote(h.matchedText()))
              .collect(Collectors.joining("|", "(?:", ")"));
      Matcher m =
          Pattern.compile(
                  EXCLUDE
                      + "\\s*("
                      + values
                      + "(?:[、,，和与及]"
                      + values
                      + ")*)(?:"
                      + Pattern.quote(first.name())
                      + ")?(?:以外|之外|外)?",
                  Pattern.CASE_INSENSITIVE)
              .matcher(question);
      if (m.find()) {
        return replace(
            "还不能直接排除「" + m.group(1) + "」，可以改为拆开对比：",
            m.group(),
            List.of(
                new ParseOutcome.Clarify.Option("按" + first.name() + "拆开", "各" + first.name())));
      }
    }
    return null;
  }

  // ------------------------------------------------------------------ thresholds

  private static ParseOutcome.@Nullable Clarify threshold(String question, List<Hit> hits) {
    Matcher m = THRESHOLD.matcher(question);
    // 没有分组时只有一个数字，直接展示即可由用户比较。
    if (hits.stream().noneMatch(h -> h.kind() == Kind.DIMENSION) || !m.find()) {
      return null;
    }
    boolean above = m.group(1) != null || m.group(3) != null;
    return replace(
        "还不能按「" + m.group().strip() + "」筛选，可以改看排名：",
        m.group(),
        List.of(new ParseOutcome.Clarify.Option(above ? "看最高的几个" : "看最低的几个", above ? "最高" : "最低")));
  }

  // ------------------------------------------------------------------ groupings

  private static ParseOutcome.@Nullable Clarify group(
      String question, List<Hit> hits, List<String> metrics, SemanticModel model, Scope scope) {
    String word = unknownGroup(question, hits);
    if (word == null) {
      return null;
    }
    var sources = metrics.stream().flatMap(k -> model.datasetsOf(k).stream()).distinct().toList();
    var options =
        model.dimensions().stream()
            .filter(d -> SemanticSearch.visible(model, d.domain(), scope))
            .filter(d ->
                sources.stream()
                    .allMatch(k ->
                        model.dataset(k).flatMap(ds -> ds.fieldForDimension(d.key())).isPresent()))
            .map(Dimension::name)
            .distinct()
            .limit(MAX_OPTIONS)
            .map(x -> new ParseOutcome.Clarify.Option(x, x))
            .toList();
    if (options.isEmpty()) {
      throw new io.staffos.common.BiException(
          io.staffos.common.ErrorCode.INVALID_QUERY, "没有识别到「" + word + "」这个维度，请调整后重新提问");
    }
    return replace("没有识别到「" + word + "」这个维度，可以换成：", word, options);
  }

  private static @Nullable String unknownGroup(String question, List<Hit> hits) {
    String metrics =
        hits.stream()
            .filter(h -> h.kind() == Kind.METRIC)
            .map(h -> Pattern.quote(h.matchedText()) + "|")
            .collect(Collectors.joining());
    Pattern each =
        Pattern.compile(
            "(?:各个?|每个|不同|(?<![部积得评])分(?![布别析类]))(\\p{IsHan}{2,8}?)(?="
                + metrics
                + "的|呢|[\\s，,。？?！!A-Za-z]|$)",
            Pattern.CASE_INSENSITIVE);
    List<String> words = new ArrayList<>();
    for (Pattern p : List.of(BY, each)) {
      Matcher m = p.matcher(question);
      while (m.find()) {
        words.add(m.group(1));
      }
    }
    return words.stream()
        .filter(w -> !NOT_A_GROUP.matcher(w).find())
        .filter(w -> hits.stream().noneMatch(h -> w.contains(h.matchedText())))
        .min(Comparator.comparingInt(question::indexOf))
        .orElse(null);
  }

  private static ParseOutcome.Clarify replace(
      String ask, String text, List<ParseOutcome.Clarify.Option> options) {
    return new ParseOutcome.Clarify(ask, "replace", text, options, true);
  }
}
