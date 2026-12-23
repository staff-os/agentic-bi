package io.staffos.agent.nlq;

import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/**
 * The ranking asked for.
 *
 * @param at where its words start; -1 when there are none
 */
record Ranking(@Nullable Integer top, boolean ascending, int at) {
  private static final Pattern TOP =
      Pattern.compile(
          "(?:前|top|TOP|Top)\\s*([0-9]+|[一二两三四五六七八九十]+)(?![0-9一二两三四五六七八九十天日周年%％]|个?月|个?星期)");
  private static final Pattern BOTTOM =
      Pattern.compile("(?:后|倒数)\\s*([0-9]+|[一二两三四五六七八九十]+)(?![0-9.%％])");
  private static final Pattern MOST =
      Pattern.compile(
          "最([高多大好低少小差])的?\\s*(?:([0-9]+|[一二两三四五六七八九十]+)\\s*[个名家位条种款类座台辆所只支张笔单项]?(?!\\s*[0-9天日周月年季]))?");
  private static final Pattern FIRST = Pattern.compile("(?:排名?|排行)?第一名?(?![个次周季月天步])");

  static Ranking read(String q) {
    Matcher t = TOP.matcher(q);
    if (t.find()) {
      return new Ranking(TimePhrases.number(t.group(1)), false, t.start());
    }
    Matcher b = BOTTOM.matcher(q);
    if (b.find()) {
      return new Ranking(TimePhrases.number(b.group(1)), true, b.start());
    }
    Matcher most = MOST.matcher(q);
    if (most.find()) {
      return most.group(2) == null
          ? new Ranking(null, false, most.start())
          : new Ranking(
              TimePhrases.number(most.group(2)), "低少小差".contains(most.group(1)), most.start());
    }
    Matcher first = FIRST.matcher(q);
    return first.find() ? new Ranking(1, false, first.start()) : new Ranking(null, false, -1);
  }

  /** The text with 前三名 and the like replaced by spaces. */
  static String unranked(String text) {
    String s = text;
    for (Pattern p : List.of(TOP, BOTTOM, MOST, FIRST)) {
      s = p.matcher(s).replaceAll(m -> " ".repeat(m.group().length()));
    }
    return s;
  }
}
