package io.staffos.agent.nlq;

import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.common.Scope;
import io.staffos.query.protocol.SemanticQuery;
import io.staffos.semantic.model.Dimension;
import io.staffos.semantic.model.SemanticModel;
import io.staffos.semantic.service.SemanticSearch;
import io.staffos.semantic.service.SemanticSearch.Hit;
import io.staffos.semantic.service.SemanticSearch.Kind;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;

/**
 * Conditions a question states but a {@link QuestionFrame} cannot hold: holidays, two periods at
 * once, limits on a change, unknown groupings and words nobody recognized. Leaving one out would
 * show a number for another question, so the user is asked instead.
 */
final class Unsupported {
  private static final Pattern BY =
      Pattern.compile("按照?(\\p{IsHan}{2,8}?)(?:维度)?来?(?=看|拆|分|统计|汇总|展示|对比|查看)");

  /** Words after 按 or 各 that do not name a dimension. */
  private static final Pattern NOT_A_GROUP =
      Pattern.compile("^[项种类自位方级]|天|日|周|星期|月|季|年|时间|顺序|排名|趋势|口径|情况|数据|结果|维度|指标");

  /** A limit in a yes-or-no question needs no filter: the figure answers it. */
  private static final Pattern YES_NO = Pattern.compile("吗|是否|有没有|能不能|了没|是不是|没有[？?]?$");

  /** What taking a condition out leaves behind. */
  private static final String DANGLING =
      "(?:在|超过|超出|高于|低于|大于|小于|多于|少于|不到)(?=的|$)|^[的，,、]+|(?<=[，,、的])的|[，,、]$";

  private static final int MAX_OPTIONS = 4;

  private Unsupported() {}

  /**
   * One message and what was recognized in it.
   *
   * @param question the message
   * @param plain the message with metric names blanked out, as long as the message
   * @param unread the message with everything recognized blanked out, as long as the message
   * @param hits the names recognized
   * @param metrics the metrics asked for, or the previous answer's for a follow-up
   * @param conditions exclusions and limits
   * @param range the period the answer would cover
   * @param lists whether the answer lists groups or periods, so that a limit can apply
   * @param followUp whether the message changes the previous answer
   */
  record Asked(
      String question,
      String plain,
      String unread,
      List<Hit> hits,
      List<String> metrics,
      Conditions conditions,
      TimePhrases.@Nullable Range range,
      boolean lists,
      boolean followUp,
      LocalDate today) {}

  /** The question to ask about the first such condition, or null when there is none. */
  static ParseOutcome.@Nullable Clarify find(Asked a, SemanticModel model, Scope scope) {
    ParseOutcome.Clarify time =
        Leftover.leftOut(a.question(), a.unread()) != null ? unread(a, model, scope) : time(a);
    if (time != null) {
      return time;
    }
    ParseOutcome.Clarify limit = limit(a);
    if (limit != null) {
      return limit;
    }
    ParseOutcome.Clarify group = group(a.question(), a.hits(), a.metrics(), model, scope);
    if (group != null) {
      return group;
    }
    ParseOutcome.Clarify computed = computed(a);
    return computed != null ? computed : unread(a, model, scope);
  }

  /** Whether a model's query states what the rules could not, so its answer may be shown. */
  static boolean stated(Asked a, SemanticQuery q) {
    QuestionFrame f = QuestionFrame.fromQuery(q, List.of());
    Conditions c = a.conditions();
    boolean timed = time(a) == null || f.dates() != null;
    boolean compared = TimePhrases.unsupportedCompare(a.plain(), a.range(), a.today()) == null;
    boolean limited =
        c.limit() == null || !a.lists() && !f.filtered().isEmpty() || q.having() != null;
    String group = unknownGroup(a.question(), a.hits());
    boolean grouped = group == null || !f.dimensions().isEmpty();
    // 没读懂的词只有变成了新的筛选才算考虑到。
    Set<String> known =
        a.hits().stream()
            .filter(h -> h.kind() == Kind.DIMENSION_VALUE)
            .map(Hit::key)
            .collect(Collectors.toSet());
    boolean read =
        words(a).stream().allMatch(w -> group != null && group.contains(w.text()))
            || !known.containsAll(f.filtered());
    return timed
        && compared
        && limited
        && grouped
        && read
        && Leftover.computed(a.unread()) == null
        && c.excluded().entrySet().stream()
            .allMatch(
                e -> f.excluded().getOrDefault(e.getKey(), List.of()).containsAll(e.getValue()));
  }

  // ------------------------------------------------------------------ analysis plans

  /**
   * What an analysis plan cannot take over from a question. Plans run over relative periods and
   * whole groups.
   */
  static ParseOutcome.@Nullable Clarify inPlan(String question, QuestionFrame f, LocalDate today) {
    if (f.dates() != null) {
      TimePhrases.Range said = TimePhrases.range(question, today);
      if (said == null || said.dates() == null) {
        throw new BiException(ErrorCode.INVALID_QUERY, "归因分析还不能使用具体日期，请改用“上周”“上个月”等时间范围");
      }
      return times("归因分析还不能使用具体日期（「" + said.label() + "」），请改选时间范围：", said.label());
    }
    if (!f.thresholds().isEmpty()) {
      throw new BiException(ErrorCode.INVALID_QUERY, "归因分析还不能按指标大小筛选，请去掉这个条件后重试");
    }
    return null;
  }

  // ------------------------------------------------------------------ time

  private static ParseOutcome.@Nullable Clarify time(Asked a) {
    String phrase = TimePhrases.unsupported(a.plain(), a.today());
    if (phrase != null) {
      String ask = "「" + phrase + "」还不能直接查询，";
      // 「上周工作日」去掉后半句仍是完整的时间。
      return a.range() != null && !a.followUp()
          ? questions(ask + "可以先看整段时间：", a, List.of(a.question().replace(phrase, "")))
          : times(ask + "请改选时间范围：", phrase);
    }
    String compare = TimePhrases.unsupportedCompare(a.plain(), a.range(), a.today());
    if (compare != null) {
      TimePhrases.Range range = a.range();
      boolean dates = range != null && range.dates() != null;
      return replace(
          (dates ? "这段时间" : "季度和年度") + "还不能和上一期比较（「" + compare + "」），可以改看同比：",
          compare,
          List.of(new ParseOutcome.Clarify.Option("同比", "同比")));
    }
    List<String> single = TimePhrases.oneRangeEach(a.plain(), a.question(), a.today());
    return single.isEmpty() ? null : questions("一次只能看一个时间范围，你想先看哪一个？", a, single);
  }

  private static ParseOutcome.Clarify times(String ask, String phrase) {
    return replace(
        ask,
        phrase,
        TimePhrases.instead(phrase).stream()
            .map(x -> new ParseOutcome.Clarify.Option(x, x))
            .toList());
  }

  // ------------------------------------------------------------------ limits

  private static ParseOutcome.@Nullable Clarify limit(Asked a) {
    String words = a.conditions().limit();
    if (words == null) {
      return null;
    }
    String unclear = a.conditions().unclear();
    if (a.lists()) {
      return unclear == null
          ? null
          : questions(
              "还不能按「" + unclear + "」筛选，可以先看全部：", a, List.of(a.question().replace(unclear, "")));
    }
    return YES_NO.matcher(a.question()).find()
        ? null
        : questions(
            "「" + words + "」需要和分组一起使用，例如“各省份”。可以先看全部：",
            a,
            List.of(a.question().replace(words, "")));
  }

  // ------------------------------------------------------------------ unread words

  private static ParseOutcome.@Nullable Clarify computed(Asked a) {
    String word = Leftover.computed(a.unread());
    if (word == null) {
      return null;
    }
    if (word.endsWith("季度")) {
      return replace(
          "还不能「" + word + "」统计，可以改看每月：",
          word,
          List.of(new ParseOutcome.Clarify.Option("每月", "每月")));
    }
    if (word.matches("[增降涨跌][速幅]|增长率")) {
      return replace(
          "「" + word + "」要和哪一期比较？",
          word,
          List.of(
              new ParseOutcome.Clarify.Option("环比", "环比"),
              new ParseOutcome.Clarify.Option("同比", "同比")));
    }
    String plain = a.question().replace(word, "");
    return questions(
        "还不能直接计算「" + word + "」，可以先看原始数值：",
        a,
        List.of(word.equals("比例") ? plain.replace("占", "和") : plain));
  }

  private static List<Leftover.Word> words(Asked a) {
    Leftover.Word leftOut = Leftover.leftOut(a.question(), a.unread());
    if (leftOut != null) {
      return List.of(leftOut);
    }
    if (a.followUp()) {
      return Leftover.words(a.unread(), a.unread().length());
    }
    // 限定词在指标和分组之前。之后的多是「怎么样」一类的话。
    String s = a.question().toLowerCase(Locale.ROOT);
    int end =
        a.hits().stream()
            .filter(h -> h.kind() != Kind.DIMENSION_VALUE)
            .mapToInt(h -> s.lastIndexOf(h.matchedText().toLowerCase(Locale.ROOT)))
            .max()
            .orElse(0);
    return Leftover.words(a.unread(), end);
  }

  private static ParseOutcome.@Nullable Clarify unread(Asked a, SemanticModel model, Scope scope) {
    List<Leftover.Word> words = words(a);
    if (words.isEmpty()) {
      return null;
    }
    String names =
        words.stream().map(w -> "「" + w.text() + "」").distinct().collect(Collectors.joining());
    if (a.followUp()) {
      List<ParseOutcome.Clarify.Option> splits =
          splits(a.metrics(), model, scope).stream()
              .map(x -> new ParseOutcome.Clarify.Option("按" + x + "拆开", "按" + x + "拆开"))
              .toList();
      if (splits.isEmpty()) {
        throw new BiException(ErrorCode.INVALID_QUERY, "没有识别到" + names + "，请换个说法后重新提问");
      }
      return replace("没有识别到" + names + "，请换个说法，或者改为：", a.question(), splits);
    }
    StringBuilder rest = new StringBuilder(a.question());
    for (Leftover.Word w : words.reversed()) {
      rest.delete(w.at(), w.at() + w.text().length());
    }
    return questions("没有识别到" + names + "，忽略它会影响结果。可以不加这个条件：", a, List.of(rest.toString()));
  }

  private static ParseOutcome.Clarify questions(String ask, Asked a, List<String> questions) {
    return replace(
        ask,
        a.question(),
        questions.stream()
            .map(x -> x.strip().replaceAll(DANGLING, ""))
            .map(x -> new ParseOutcome.Clarify.Option(x, x))
            .toList());
  }

  // ------------------------------------------------------------------ groupings

  private static ParseOutcome.@Nullable Clarify group(
      String question, List<Hit> hits, List<String> metrics, SemanticModel model, Scope scope) {
    String word = unknownGroup(question, hits);
    if (word == null) {
      return null;
    }
    var options =
        splits(metrics, model, scope).stream()
            .map(x -> new ParseOutcome.Clarify.Option(x, x))
            .toList();
    if (options.isEmpty()) {
      throw new BiException(ErrorCode.INVALID_QUERY, "没有识别到「" + word + "」这个维度，请调整后重新提问");
    }
    return replace("没有识别到「" + word + "」这个维度，可以换成：", word, options);
  }

  /** Names of the dimensions every metric can be split by. */
  private static List<String> splits(List<String> metrics, SemanticModel model, Scope scope) {
    var sources = metrics.stream().flatMap(k -> model.datasetsOf(k).stream()).distinct().toList();
    return model.dimensions().stream()
        .filter(d -> SemanticSearch.visible(model, d.domain(), scope))
        .filter(d ->
            sources.stream()
                .allMatch(
                    k -> model.dataset(k).flatMap(ds -> ds.fieldForDimension(d.key())).isPresent()))
        .map(Dimension::name)
        .distinct()
        .limit(MAX_OPTIONS)
        .toList();
  }

  private static @Nullable String unknownGroup(String question, List<Hit> hits) {
    String metrics =
        hits.stream()
            .filter(h -> h.kind() == Kind.METRIC)
            .map(h -> Pattern.quote(h.matchedText()) + "|")
            .collect(Collectors.joining());
    Pattern each =
        Pattern.compile(
            "(?:各个?|每个|不同|哪个|哪些|哪家|(?<![部积得评])分(?![布别析类]))(\\p{IsHan}{2,8}?)(?="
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
        .filter(w ->
            hits.stream()
                .noneMatch(h ->
                    w.contains(h.matchedText())
                        // 「各门店」里的门店是渠道的一个取值，不是分组。
                        && !(h.kind() == Kind.DIMENSION_VALUE && w.equals(h.matchedText()))))
        .min(Comparator.comparingInt(question::indexOf))
        .orElse(null);
  }

  private static ParseOutcome.Clarify replace(
      String ask, String text, List<ParseOutcome.Clarify.Option> options) {
    return new ParseOutcome.Clarify(ask, "replace", text, options, true);
  }
}
