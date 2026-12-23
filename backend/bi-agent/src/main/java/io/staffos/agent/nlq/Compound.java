package io.staffos.agent.nlq;

import io.staffos.agent.nlq.Extra.Streak;
import io.staffos.semantic.service.SemanticSearch.Hit;
import io.staffos.semantic.service.SemanticSearch.Kind;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/**
 * 两个指标的比值、连续变化和按变化排名。
 *
 * @param numerator 比值的分子；没有比值时为 null
 * @param ranked 按变化排名的方式；{@link #ASK} 表示没说清按幅度还是按数量
 * @param falls 按下降还是上升排名
 * @param top 按变化排名时要几个，没说时为 null
 * @param rest 去掉这些说法后的文字，长度不变
 */
record Compound(
    @Nullable String numerator,
    @Nullable String denominator,
    @Nullable Streak streak,
    @Nullable String ranked,
    boolean falls,
    @Nullable Integer top,
    String rest) {
  static final String ASK = "ask";

  private static final Pattern OF = Pattern.compile("\\s*占了?\\s*(?:同期|当期)?\\s*的?\\s*");

  /** 追问里省略了分子。 */
  private static final Pattern BARE_OF =
      Pattern.compile("(?:那么?|它们?|这个?|这些)?\\s*(占了?\\s*(?:同期|当期)?\\s*的?\\s*)$");

  private static final Pattern PART =
      Pattern.compile("\\s*的?\\s*(?:比例|比重|百分比|占比|比率|份额|多少|多大|几成|比(?![较上]))");
  private static final Pattern OVER = Pattern.compile("\\s*(?:除以|/|÷)\\s*");
  private static final Pattern AND = Pattern.compile("\\s*(?:[和与跟同对比])\\s*的?\\s*");
  private static final Pattern QUOTIENT = Pattern.compile("\\s*的?\\s*(?:比值|之比|比率)");

  private static final String NUMBER = "([0-9]+|[一二两三四五六七八九十]+)";
  private static final String PERIOD = "\\s*(个?月|个?季度|周|个?星期|天|日)";
  private static final String MOVE =
      "(持续下降|持续上升|持续上涨|持续增长|下降|下滑|下跌|减少|降低|走低|回落|上升|上涨|增长|增加|提升|提高|走高|升高)了?";
  private static final Pattern STREAK =
      Pattern.compile(
          "(?:(?:最近|近|过去)\\s*)?连续\\s*"
              + NUMBER
              + PERIOD
              + "\\s*(?:都|均|环比|在|出现|呈现?)*\\s*"
              + MOVE
              + "|(?:(?:最近|近|过去)\\s*)?连续\\s*"
              + MOVE
              + "\\s*"
              + NUMBER
              + PERIOD);

  private static final Pattern RANKED =
      Pattern.compile(
          "(环比|同比)?\\s*的?\\s*(?:(降幅|跌幅|增幅|涨幅|增速|增长率|下降率)\\s*(?:排名)?\\s*(?:最[大高快]|(?=前))"
              + "|(下降|下滑|下跌|减少|降低|上升|上涨|增长|增加|提升|提高)了?(幅度|比例|百分比|额|金额|数量|量|绝对值)?得?\\s*最([多大高快猛厉]害?))的?");

  private static final Pattern HOW_MANY = Pattern.compile("\\s*前?\\s*" + NUMBER + "\\s*[个名家座条种位]");

  private static final Pattern WHY = Pattern.compile("为什么|为何|为啥|原因|归因|导致|造成|拉动|拖累|影响|贡献");
  private static final String FALLS = "(?s).*(?:降|跌|滑|少|低|回落).*";

  private record Span(int start, int end, String key) {}

  /**
   * @param question 问题原文
   * @param plain 指标名已替换为空格的问题，长度相同
   * @param before 上一轮唯一的指标；「占电费的比例呢」以它为分子
   */
  static Compound read(
      String question, String plain, List<Hit> hits, @Nullable String before, LocalDate today) {
    StringBuilder rest = new StringBuilder(plain);
    List<Span> named = spans(question, hits);
    Ratio ratio = ratio(question, plain, named, rest);
    if (ratio == null && before != null && !named.isEmpty()) {
      ratio = ofPrevious(plain, named.getFirst(), before, rest, today);
    }
    Streak streak = streak(rest);
    Ranked ranked = streak == null && !WHY.matcher(question).find() ? ranked(rest) : Ranked.NONE;
    return new Compound(
        ratio == null ? null : ratio.numerator(),
        ratio == null ? null : ratio.denominator(),
        streak,
        ranked.by(),
        ranked.falls(),
        ranked.top(),
        rest.toString());
  }

  private record Ratio(String numerator, String denominator) {}

  private record Ranked(@Nullable String by, boolean falls, @Nullable Integer top) {
    static final Ranked NONE = new Ranked(null, false, null);
  }

  /** 「A占B的比例」「A除以B」「每A的B」。识别出的文字从 {@code rest} 中去掉。 */
  private static @Nullable Ratio ratio(
      String question, String plain, List<Span> named, StringBuilder rest) {
    for (int i = 0; i + 1 < named.size(); i++) {
      Span a = named.get(i);
      Span b = named.get(i + 1);
      if (a.key().equals(b.key())) {
        continue;
      }
      if (a.start() > 0
          && question.charAt(a.start() - 1) == '每'
          && plain.substring(a.end(), b.start()).matches("\\s*的?\\s*")) {
        // 「每工时合格数量」是合格数量除以工时。
        Conditions.blank(rest, a.start() - 1, b.end());
        return new Ratio(b.key(), a.key());
      }
      String between = plain.substring(a.end(), b.start());
      Matcher after = PART.matcher(plain).region(b.end(), plain.length());
      Matcher quotient = QUOTIENT.matcher(plain).region(b.end(), plain.length());
      int end =
          OF.matcher(between).matches() && after.lookingAt()
              ? after.end()
              : AND.matcher(between).matches() && quotient.lookingAt()
                  ? quotient.end()
                  : OVER.matcher(between).matches()
                      ? quotient.lookingAt() ? quotient.end() : b.end()
                      : -1;
      if (end >= 0) {
        Conditions.blank(rest, a.end(), end);
        return new Ratio(a.key(), b.key());
      }
    }
    return null;
  }

  /** 「占电费的比例呢」以上一轮唯一的指标为分子。 */
  private static @Nullable Ratio ofPrevious(
      String plain, Span of, String before, StringBuilder rest, LocalDate today) {
    Matcher after = PART.matcher(plain).region(of.end(), plain.length());
    Matcher bare = BARE_OF.matcher(plain.substring(0, of.start()));
    if (of.key().equals(before)
        || !bare.find()
        || !TimePhrases.without(plain.substring(0, bare.start()), today).isBlank()
        || !after.lookingAt()) {
      return null;
    }
    Conditions.blank(rest, bare.start(), after.end());
    return new Ratio(before, of.key());
  }

  /** 「环比降幅最大的3个」按变化排名。 */
  private static Ranked ranked(StringBuilder rest) {
    Matcher m = RANKED.matcher(rest.toString());
    if (!m.find()) {
      return Ranked.NONE;
    }
    String noun = m.group(2);
    String measure = String.valueOf(m.group(4));
    String most = String.valueOf(m.group(5));
    boolean falls = (noun == null ? m.group(3) : noun).matches(FALLS);
    String by =
        noun != null || measure.matches("幅度|比例|百分比") || most.matches("[快猛厉].*")
            ? Extra.BY_RATE
            : measure.matches("额|金额|数量|量|绝对值") ? Extra.BY_AMOUNT : ASK;
    Matcher many = HOW_MANY.matcher(rest.toString()).region(m.end(), rest.length());
    boolean counted = many.lookingAt();
    Integer top = counted ? TimePhrases.number(many.group(1)) : null;
    Conditions.blank(rest, m.start(), counted ? many.end() : m.end());
    if (m.group(1) != null) {
      // 对比方式仍由时间解析识别。
      rest.replace(m.start(1), m.end(1), m.group(1));
    }
    return new Ranked(by, falls, top);
  }

  private static @Nullable Streak streak(StringBuilder rest) {
    Matcher m = STREAK.matcher(rest.toString());
    if (!m.find()) {
      return null;
    }
    // 「连续3个月下降」和「连续下降3个月」。
    boolean first = m.group(1) != null;
    String move = first ? m.group(3) : m.group(4);
    int n = TimePhrases.number(first ? m.group(1) : m.group(5));
    if (n < 2 || n > 12) {
      return null;
    }
    String unit = first ? m.group(2) : m.group(6);
    String grain =
        unit.endsWith("月")
            ? "month"
            : unit.endsWith("季度") ? "quarter" : unit.matches("天|日") ? "day" : "week";
    Conditions.blank(rest, m.start(), m.end());
    return new Streak(n, move.matches(FALLS), grain);
  }

  /** 连续 N 期变化要比较最近 N+1 个完整周期。 */
  static Dates periods(Streak s, LocalDate today) {
    LocalDate next =
        switch (s.grain()) {
          case "day" -> today;
          case "week" -> today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
          case "month" -> today.withDayOfMonth(1);
          default -> today.withDayOfMonth(1).withMonth((today.getMonthValue() - 1) / 3 * 3 + 1);
        };
    int n = s.n() + 1;
    LocalDate start =
        switch (s.grain()) {
          case "day" -> next.minusDays(n);
          case "week" -> next.minusWeeks(n);
          case "month" -> next.minusMonths(n);
          default -> next.minusMonths(3L * n);
        };
    return new Dates(start, next.minusDays(1));
  }

  private static List<Span> spans(String question, List<Hit> hits) {
    String s = question.toLowerCase(Locale.ROOT);
    List<Span> all = new ArrayList<>();
    for (Hit h : hits) {
      if (h.kind() == Kind.METRIC) {
        String word = h.matchedText().toLowerCase(Locale.ROOT);
        for (int i = s.indexOf(word); i >= 0; i = s.indexOf(word, i + word.length())) {
          all.add(new Span(i, i + word.length(), h.key()));
        }
      }
    }
    all.sort(
        Comparator.comparingInt(Span::start)
            .thenComparing(Comparator.comparingInt(Span::end).reversed()));
    List<Span> out = new ArrayList<>();
    for (Span x : all) {
      if (out.isEmpty() || out.getLast().end() <= x.start()) {
        out.add(x);
      }
    }
    return out;
  }

  // ------------------------------------------------------------------ 或者

  /** 「或」连接了什么。 */
  enum Or {
    /** 没有「或」，或者连接的是同一个维度的取值。 */
    NONE,
    /** 连接了两个维度的取值，满足其一即可。 */
    EITHER,
    /** 连接了还不能表达的条件。 */
    UNCLEAR
  }

  private static final Pattern OR = Pattern.compile("或者是?|或是|(?<!抑)或(?![许多以更])");

  static Or or(
      String question, Map<String, List<String>> filters, List<Hit> hits, boolean limited) {
    Matcher m = OR.matcher(question);
    boolean either = false;
    while (m.find()) {
      List<String> left = beside(question.substring(0, m.start()), hits, filters, false);
      List<String> right = beside(question.substring(m.end()), hits, filters, true);
      if (left.isEmpty() || right.isEmpty()) {
        if (limited || !left.isEmpty() || !right.isEmpty()) {
          return Or.UNCLEAR;
        }
        continue;
      }
      if (left.stream().noneMatch(right::contains)) {
        either = true;
      }
    }
    if (!either) {
      return Or.NONE;
    }
    return filters.size() == 2 && !limited && apart(question, hits, filters)
        ? Or.EITHER
        : Or.UNCLEAR;
  }

  /** 「上海特来电或者杭州」里城市出现在两侧，不能理解为城市或运营商。 */
  private static boolean apart(String question, List<Hit> hits, Map<String, List<String>> filters) {
    String s = question.toLowerCase(Locale.ROOT);
    List<int[]> ranges = new ArrayList<>();
    for (String d : filters.keySet()) {
      int[] range = {Integer.MAX_VALUE, -1};
      for (Hit h : hits) {
        if (h.kind() == Kind.DIMENSION_VALUE && h.key().equals(d)) {
          String word = h.matchedText().toLowerCase(Locale.ROOT);
          range[0] = Math.min(range[0], s.indexOf(word));
          range[1] = Math.max(range[1], s.lastIndexOf(word));
        }
      }
      ranges.add(range);
    }
    int[] a = ranges.getFirst();
    int[] b = ranges.getLast();
    return a[1] < b[0] || b[1] < a[0];
  }

  /** 紧挨着「或」的取值属于哪些维度。 */
  private static List<String> beside(
      String text, List<Hit> hits, Map<String, List<String>> filters, boolean after) {
    String s = text.strip().toLowerCase(Locale.ROOT);
    return hits.stream()
        .filter(h -> h.kind() == Kind.DIMENSION_VALUE && filters.containsKey(h.key()))
        .filter(h -> {
          String word = h.matchedText().toLowerCase(Locale.ROOT);
          return after ? s.startsWith(word) : s.endsWith(word) || s.endsWith(word + "的");
        })
        .map(Hit::key)
        .distinct()
        .toList();
  }
}
