package io.staffos.agent.nlq;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/** Recognizes Chinese time phrases: ranges, trend grains and comparisons. */
final class TimePhrases {
  /** A recognized range. */
  record Range(String relative, @Nullable Integer n, String label) {}

  private static final List<Map.Entry<String, String>> FIXED =
      List.of(
          Map.entry("上周", "last_week"),
          Map.entry("上星期", "last_week"),
          Map.entry("上个星期", "last_week"),
          Map.entry("上礼拜", "last_week"),
          Map.entry("上个礼拜", "last_week"),
          Map.entry("本星期", "this_week"),
          Map.entry("这星期", "this_week"),
          Map.entry("这个星期", "this_week"),
          Map.entry("这个季度", "this_quarter"),
          Map.entry("本周", "this_week"),
          Map.entry("这周", "this_week"),
          Map.entry("上个月", "last_month"),
          Map.entry("上月", "last_month"),
          Map.entry("本月", "this_month"),
          Map.entry("这个月", "this_month"),
          Map.entry("上季度", "last_quarter"),
          Map.entry("上个季度", "last_quarter"),
          Map.entry("本季度", "this_quarter"),
          Map.entry("去年", "last_year"),
          Map.entry("今年", "ytd"),
          Map.entry("年初至今", "ytd"),
          Map.entry("昨天", "yesterday"),
          Map.entry("昨日", "yesterday"),
          Map.entry("今天", "today"),
          Map.entry("今日", "today"));
  private static final Pattern LAST_N =
      Pattern.compile(
          "(?:近|最近|过去)\\s*(?:([0-9]+|[一二两三四五六七八九十]+)\\s*(天|日|周|个?星期|个?月|个?季度|年)|(半年|半个月))");

  /** The period a figure is compared with, which is not the period asked for. */
  private static final String REFERENCE = "(?:上上?个?(?:周|星期|礼拜|月|季度)|前一天|前天|前一周|昨[天日]|去年)";

  private static final Pattern COMPARED_WITH =
      Pattern.compile(
          "(?:[和与跟同比较]|相比)?(?:去年|上年)同期|(?<!占)(?:比|较)于?"
              + REFERENCE
              + "|[和与跟同]"
              + REFERENCE
              + "(?=相?比|对比|比较|相较)");

  /** Data arrives a day late, so 截至昨天 adds nothing to a period that is still running. */
  private static final Pattern SO_FAR = Pattern.compile("截[至止]到?(?:昨[天日]|今[天日])");

  private static final String NUMBER = "(?:[0-9]{1,2}|[一二三四五六七八九]?十[一二三四五六七八九]?|[一二三四五六七八九])";
  private static final String YEAR = "(?:(?:20[0-9]{2}|去|今|本|前)年)";
  private static final String DAY =
      "(?:"
          + YEAR
          + "?"
          + NUMBER
          + "月份?(?:"
          + NUMBER
          + "[日号])?|20[0-9]{2}[-/.][0-9]{1,2}(?:[-/.][0-9]{1,2})?)";
  private static final String WEEKDAY =
      "(?:周|星期|礼拜)(?:末|[一二三四五六](?![共起直下个大种类名省项])|[天日](?![均报活环同趋走]))";
  private static final String TO = "\\s*[到至~～—、和与及-]\\s*";

  /** Periods that are recognized but have no relative name. */
  private static final Pattern UNSUPPORTED =
      Pattern.compile(
          "上上个?(?:周|星期|礼拜|月|季度)|大?前天"
              + ("|(?<![0-9上每近下个十])" + DAY + "(?:" + TO + "(?:" + DAY + "|" + NUMBER + "[日号]))*")
              + "|(?<![0-9.])[0-9]{1,2}[./][0-9]{1,2}\\s*[到至~～—-]\\s*[0-9]{1,2}[./][0-9]{1,2}"
              + ("|" + YEAR + "?(?:[上下]半年|第?[一二三四1-4]季度|[Qq][1-4])")
              + ("|[上本这]?" + WEEKDAY + "(?:" + TO + "[上本这]?" + WEEKDAY + ")*")
              + "|(?:最?近|前|这)几个?(?:天|日|周|星期|月|季度|年)"
              + "|前[0-9一二两三四五六七八九十]+个?(?:天|日|周|星期|月|季度|年)"
              + "|(?:[上本这去今]个?)?财年|前年|20[0-9]{2}年"
              + "|双十一|双11|双十二|双12|国庆节?|春节|五一|元旦|中秋节?|端午节?|清明节?");

  private TimePhrases() {}

  static @Nullable Range range(String q) {
    List<Range> found = ranges(q);
    return found.isEmpty() ? null : found.getFirst();
  }

  /** Every period asked for, in the order of the sentence; labels are the matched words. */
  private static List<Range> ranges(String q) {
    // 「比上周」「和去年同期比」说的是对比对象，只有没说其他时间时才当作时间范围。
    List<Range> own = named(withoutReference(q));
    return own.isEmpty() ? named(q.replaceAll("(去年|上年)同期|[比较]于?去年", " ")) : own;
  }

  private static String withoutReference(String q) {
    String rest = COMPARED_WITH.matcher(q).replaceAll(" ");
    String open = SO_FAR.matcher(rest).replaceAll(" ");
    return named(open).isEmpty() ? rest : open;
  }

  private static List<Range> named(String q) {
    Map<Integer, Range> found = new TreeMap<>();
    StringBuilder rest = new StringBuilder(q);
    Matcher m = LAST_N.matcher(q);
    while (m.find()) {
      found.put(m.start(), lastN(m));
      blank(rest, m.start(), m.end());
    }
    for (Map.Entry<String, String> e : FIXED) {
      for (int i = rest.indexOf(e.getKey()); i >= 0; i = rest.indexOf(e.getKey())) {
        found.put(i, new Range(e.getValue(), null, e.getKey()));
        blank(rest, i, i + e.getKey().length());
      }
    }
    // 「今年上季度」只是一个时间。
    Set<Integer> outer = new HashSet<>();
    found.forEach((at, r) -> {
      if (r.label().equals("今年") && found.containsKey(at + 2)) {
        outer.add(at);
      }
    });
    outer.forEach(found::remove);
    return List.copyOf(found.values());
  }

  private static void blank(StringBuilder s, int from, int to) {
    s.replace(from, to, " ".repeat(to - from));
  }

  private static Range lastN(Matcher m) {
    if (m.group(3) != null) {
      return m.group(3).equals("半年")
          ? new Range("last_n_months", 6, m.group())
          : new Range("last_n_days", 15, m.group());
    }
    int n = number(m.group(1));
    String unit = m.group(2);
    if (unit.contains("天") || unit.contains("日")) {
      return new Range("last_n_days", n, m.group());
    }
    if (unit.contains("季度")) {
      return new Range("last_n_months", 3 * n, m.group());
    }
    if (unit.contains("年")) {
      return new Range("last_n_months", 12 * n, m.group());
    }
    return new Range(unit.contains("月") ? "last_n_months" : "last_n_weeks", n, m.group());
  }

  /** A period in the question that cannot be asked for yet, or null. */
  static @Nullable String unsupported(String q) {
    String s = LAST_N.matcher(withoutReference(q)).replaceAll(" ");
    Matcher m = UNSUPPORTED.matcher(s);
    return m.find() ? m.group() : null;
  }

  /** The words that ask to compare a quarter or a year with the one before; the engine cannot. */
  static @Nullable String unsupportedCompare(String q) {
    Range r = range(q);
    if (r == null
        || !r.relative().matches(".*(quarter|year)|ytd")
        || !"wow".equals(compare(q, r))) {
      return null;
    }
    Matcher m = Pattern.compile("环比|[比较]于?" + REFERENCE).matcher(q);
    return m.find() ? m.group() : null;
  }

  /** Periods to offer in place of an unsupported one, nearest first. */
  static List<String> instead(String phrase) {
    if (phrase.startsWith("上上")) {
      return phrase.contains("月")
          ? List.of("上个月", "近2个月")
          : phrase.contains("季") ? List.of("上季度", "近6个月") : List.of("上周", "近2周");
    }
    if (phrase.matches("[上本这]?(周|星期|礼拜).*")) {
      return List.of(phrase.startsWith("上") ? "上周每天" : "本周每天", "近7天");
    }
    if (phrase.endsWith("前天")) {
      return List.of("昨天", "近7天每天");
    }
    if (phrase.matches("(最?近|前|这).*[天日周期]")) {
      return List.of("近7天", "近2周", "近30天");
    }
    return phrase.matches(".*[日号]")
        ? List.of("近7天", "近30天", "本月", "上个月")
        : List.of("本月", "上个月", "本季度", "今年");
  }

  /** The question once for each period when it names several; empty when it names one or none. */
  static List<String> oneRangeEach(String q) {
    List<Range> all = ranges(q);
    if (all.stream().map(Range::relative).distinct().count() < 2) {
      return List.of();
    }
    List<String> out = new ArrayList<>();
    for (Range keep : all) {
      String one = q;
      for (Range other : all) {
        if (!other.label().equals(keep.label())) {
          String word = Pattern.quote(other.label());
          one = one.replaceFirst("[和与及跟同、]" + word + "|" + word + "[和与及跟同、]?", "");
        }
      }
      if (!out.contains(one)) {
        out.add(one);
      }
    }
    return out;
  }

  static @Nullable String grain(String q, @Nullable Range range) {
    if (q.matches(".*(每天|按天|按日|每日|日趋势|逐日).*")) {
      return "day";
    }
    if (q.matches(".*(每个?周|每个?星期|按周|周趋势|逐周).*")) {
      return "week";
    }
    if (q.matches(".*(每个?月|按月|月趋势|逐月|月度).*")) {
      return "month";
    }
    if (q.matches(".*(趋势|走势|变化曲线).*")) {
      if (range != null && range.relative().endsWith("months")) {
        return "month";
      }
      return range != null && range.relative().endsWith("days") ? "day" : "week";
    }
    return null;
  }

  static @Nullable String compare(String q, @Nullable Range range) {
    if (q.contains("同比") || q.matches(".*((去年|上年)同期|[比较]于?去年|[和与跟同]去年(相?比|对比|比较)).*")) {
      return "yoy";
    }
    if (!q.contains("环比")
        && !COMPARED_WITH.matcher(q).find()
        && !q.matches(".*(涨|跌|降|增长)了?(多少|几).*")) {
      return null;
    }
    if (range == null) {
      return "wow";
    }
    String r = range.relative();
    if (r.contains("month")) {
      return "mom";
    }
    if (r.equals("yesterday") || r.equals("today") || r.equals("last_n_days")) {
      return "dod";
    }
    return "wow";
  }

  static int number(String s) {
    if (s.chars().allMatch(Character::isDigit)) {
      return Integer.parseInt(s);
    }
    String digits = "零一二三四五六七八九";
    if (s.equals("两")) {
      return 2;
    }
    if (s.equals("十")) {
      return 10;
    }
    if (s.startsWith("十")) {
      return 10 + digits.indexOf(s.charAt(1));
    }
    if (s.endsWith("十")) {
      return digits.indexOf(s.charAt(0)) * 10;
    }
    if (s.length() == 3 && s.charAt(1) == '十') {
      return digits.indexOf(s.charAt(0)) * 10 + digits.indexOf(s.charAt(2));
    }
    return Math.max(1, digits.indexOf(s.charAt(0)));
  }
}
