package io.staffos.agent.nlq;

import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/** Recognizes Chinese time phrases: ranges, trend grains and comparisons. */
final class TimePhrases {
  /** A recognized range. */
  record Range(String relative, @Nullable Integer n, String label) {}

  private static final List<Map.Entry<String, String>> FIXED =
      List.of(
          Map.entry("上上周", "__unsupported"),
          Map.entry("上周", "last_week"),
          Map.entry("上星期", "last_week"),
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
      Pattern.compile("(?:近|最近|过去)\\s*([0-9]+|[一二两三四五六七八九十]+)\\s*(天|日|周|个?星期|个?月)");

  private TimePhrases() {}

  static @Nullable Range range(String q) {
    Matcher m = LAST_N.matcher(q);
    if (m.find()) {
      int n = number(m.group(1));
      String unit = m.group(2);
      String rel =
          unit.contains("天") || unit.contains("日")
              ? "last_n_days"
              : unit.contains("月") ? "last_n_months" : "last_n_weeks";
      return new Range(rel, n, m.group());
    }
    for (Map.Entry<String, String> e : FIXED) {
      if (q.contains(e.getKey())) {
        return "__unsupported".equals(e.getValue())
            ? null
            : new Range(e.getValue(), null, e.getKey());
      }
    }
    return null;
  }

  static @Nullable String grain(String q, @Nullable Range range) {
    if (q.matches(".*(每天|按天|按日|每日|日趋势|逐日).*")) {
      return "day";
    }
    if (q.matches(".*(每周|按周|周趋势|逐周).*")) {
      return "week";
    }
    if (q.matches(".*(每月|按月|月趋势|逐月|月度).*")) {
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
    if (q.contains("同比")) {
      return "yoy";
    }
    if (!q.contains("环比") && !q.matches(".*(比上周|较上周|比前一天|比上月|较上月).*")) {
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
