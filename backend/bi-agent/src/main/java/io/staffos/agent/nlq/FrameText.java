package io.staffos.agent.nlq;

import io.staffos.semantic.model.Dimension;
import io.staffos.semantic.model.SemanticModel;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;

/**
 * A frame put into words: the "理解为" lines, the condition chips an answer shows and the question
 * that asks for the same thing without any context.
 */
public final class FrameText {
  /**
   * One condition chip.
   *
   * @param kind metric, calc, time, grain, filter, dimension, compare, threshold or top
   * @param label what the chip says
   * @param remove the follow-up that takes the condition away; null when it cannot be removed
   */
  public record Condition(String kind, String label, @Nullable String remove) {}

  private static final Map<String, String> FIXED_LABELS =
      Map.ofEntries(
          Map.entry("last_week", "上周"),
          Map.entry("this_week", "本周"),
          Map.entry("last_month", "上个月"),
          Map.entry("this_month", "本月"),
          Map.entry("last_quarter", "上季度"),
          Map.entry("this_quarter", "本季度"),
          Map.entry("last_year", "去年"),
          Map.entry("ytd", "今年"),
          Map.entry("yesterday", "昨天"),
          Map.entry("today", "今天"));

  private FrameText() {}

  /** The time range in words, as the parser reads it back; null when there is none. */
  public static @Nullable String range(@Nullable String relative, @Nullable Integer n) {
    if (relative == null) {
      return null;
    }
    int count = n == null ? 1 : n;
    return switch (relative) {
      case "last_n_days" -> "近" + count + "天";
      case "last_n_weeks" -> "近" + count + "周";
      case "last_n_months" -> "近" + count + "个月";
      default -> FIXED_LABELS.getOrDefault(relative, relative);
    };
  }

  /** The period a frame covers in words; null when there is none. */
  public static @Nullable String period(QuestionFrame f) {
    Dates dates = f.dates();
    return dates != null ? dates.label() : range(f.range(), f.n());
  }

  /** The limits on metrics, e.g. GMV不低于50万，GMV环比下降超过10%. */
  static String limits(QuestionFrame f, SemanticModel model) {
    return f.thresholds().stream()
        .map(t -> named(metricName(model, t.metric()), t.calc()) + limit(t, f, model))
        .collect(Collectors.joining("，"));
  }

  private static String limit(Threshold t, QuestionFrame f, SemanticModel model) {
    boolean percent =
        model.metric(t.metric()).filter(m -> "percent".equals(m.format())).isPresent();
    String unit = model.metric(t.metric()).map(m -> m.unit().strip()).orElse("");
    return t.text(percent, compare(String.valueOf(f.compare())), unit);
  }

  /** A metric with its calculation: GMV占比, 日均GMV. */
  private static String named(String metric, @Nullable String calc) {
    if (calc == null) {
      return metric;
    }
    return QuestionFrame.SHARE.equals(calc) ? metric + calc(calc) : calc(calc) + metric;
  }

  static String calc(String calc) {
    return QuestionFrame.SHARE.equals(calc) ? "占比" : "日均";
  }

  static String grain(String grain) {
    return switch (grain) {
      case "day" -> "日趋势";
      case "month" -> "月趋势";
      case "quarter" -> "季度趋势";
      default -> "周趋势";
    };
  }

  static String compare(String compare) {
    return "yoy".equals(compare) ? "同比" : "环比";
  }

  static String top(int top, boolean ascending) {
    return (ascending ? "后" : "前") + top + "名";
  }

  /** The "理解为" lines. */
  public static List<String> understood(QuestionFrame f, SemanticModel model) {
    List<String> out = new ArrayList<>();
    f.metrics().forEach(m -> out.add("指标：" + metricName(model, m)));
    if (f.extra().either()) {
      out.add(either(f, model));
    } else {
      f.filters().forEach((d, v) -> out.add(dimName(model, d) + "：" + values(model, d, v)));
    }
    f.excluded().forEach((d, v) -> out.add(dimName(model, d) + "：不含" + values(model, d, v)));
    f.extra().rows().forEach(r -> out.add("单条" + r.noun() + "：" + r.text()));
    f.dimensions().forEach(d -> out.add("按" + dimName(model, d) + "拆分"));
    out.addAll(extras(f, model));
    String time = period(f);
    if (time != null) {
      out.add("时间：" + time);
    }
    if (f.grain() != null) {
      out.add("趋势粒度：" + f.grain());
    }
    String calc = f.calc();
    if (calc != null) {
      out.add("计算：" + calc(calc));
    }
    if (f.compare() != null) {
      out.add("对比：" + f.compare());
    }
    if (!f.thresholds().isEmpty()) {
      out.add("条件：" + limits(f, model));
    }
    if (f.top() != null) {
      out.add((f.ascending() ? "后 " : "前 ") + f.top() + " 名");
    }
    return out;
  }

  private static String values(SemanticModel model, String dimension, List<String> values) {
    return model
        .dimension(dimension)
        .map(d -> String.join("、", values.stream().map(d::text).toList()))
        .orElseGet(() -> String.join("、", values));
  }

  private static String either(QuestionFrame f, SemanticModel model) {
    List<String> parts = new ArrayList<>();
    f.filters().forEach((d, v) -> parts.add(dimName(model, d) + "：" + values(model, d, v)));
    return String.join(" 或 ", parts);
  }

  /** 比值、连续变化、变化排名和明细的说明，写明比较的时期和方法。 */
  private static List<String> extras(QuestionFrame f, SemanticModel model) {
    List<String> out = new ArrayList<>();
    Extra x = f.extra();
    if (x.ratio()) {
      out.add(
          "计算："
              + metricName(model, f.metrics().getFirst())
              + " ÷ "
              + metricName(model, f.metrics().getLast()));
    }
    Extra.Streak streak = x.streak();
    if (streak != null) {
      out.add("条件：" + streak.text() + "，比较最近 " + (streak.n() + 1) + " 个完整周期");
    }
    String ranked = x.ranked();
    if (ranked != null) {
      out.add(
          "排序：" + compare(String.valueOf(f.compare())) + Extra.rankedText(ranked, f.ascending()));
    }
    if (x.detail() != null) {
      out.add("逐条列出原始记录");
    }
    return out;
  }

  /** The chips of an answer; filters, splits, comparison and ranking can be taken away. */
  public static List<Condition> conditions(QuestionFrame f, SemanticModel model) {
    List<Condition> out = new ArrayList<>();
    f.metrics().forEach(m -> out.add(new Condition("metric", metricName(model, m), null)));
    String calc = f.calc();
    if (calc != null) {
      out.add(new Condition("calc", calc(calc), "不看" + calc(calc)));
    }
    String time = period(f);
    if (time != null) {
      out.add(new Condition("time", time, null));
    }
    String g = f.grain();
    if (g != null) {
      out.add(new Condition("grain", grain(g), null));
    }
    if (f.extra().either()) {
      out.add(new Condition("filter", either(f, model), null));
    } else {
      f.filters()
          .forEach((d, v) -> {
            String name = dimName(model, d);
            out.add(new Condition("filter", name + "：" + values(model, d, v), "去掉" + name + "筛选"));
          });
    }
    f.excluded()
        .forEach((d, v) -> {
          String name = dimName(model, d);
          out.add(new Condition("filter", name + "：不含" + values(model, d, v), "去掉" + name + "筛选"));
        });
    f.extra().rows().forEach(r -> out.add(new Condition("threshold", r.text(), "去掉数值条件")));
    f.dimensions()
        .forEach(d -> {
          String name = dimName(model, d);
          out.add(new Condition("dimension", "按" + name + "拆分", "不按" + name + "拆分"));
        });
    String c = f.compare();
    if (c != null) {
      out.add(new Condition("compare", compare(c), "不对比"));
    }
    if (!f.thresholds().isEmpty()) {
      out.add(new Condition("threshold", limits(f, model), "去掉数值条件"));
    }
    Extra x = f.extra();
    if (x.ratio()) {
      out.add(
          new Condition(
              "calc",
              metricName(model, f.metrics().getFirst())
                  + "/"
                  + metricName(model, f.metrics().getLast()),
              null));
    }
    Extra.Streak streak = x.streak();
    if (streak != null) {
      out.add(new Condition("threshold", streak.text(), null));
    }
    if (x.detail() != null) {
      out.add(new Condition("calc", "明细", null));
    }
    Integer t = f.top();
    String ranked = x.ranked();
    if (ranked != null) {
      String text = compare(String.valueOf(c)) + Extra.rankedText(ranked, f.ascending());
      out.add(new Condition("top", t == null ? text : text + "的前" + t + "名", "不排名"));
    } else if (t != null) {
      out.add(new Condition("top", top(t, f.ascending()), "不排名"));
    }
    return out;
  }

  /**
   * A question that asks for the same thing on its own, e.g. 上周华南按渠道的GMV前5名. The rule parser reads
   * it back to the same frame.
   */
  public static String standalone(QuestionFrame f, SemanticModel model) {
    StringBuilder s = new StringBuilder();
    Extra x = f.extra();
    range(s, f, model);
    String c = f.compare();
    String calc = f.calc();
    // 「占比环比」说的是占比的变化，因此同时对比时占比放在后面。
    boolean shareLast = c != null && QuestionFrame.SHARE.equals(calc);
    String names =
        String.join(
            x.ratio() ? "占" : "和", f.metrics().stream().map(m -> metricName(model, m)).toList());
    s.append(shareLast ? names : named(names, calc)).append(x.ratio() ? "的比例" : "");
    if (x.detail() != null) {
      s.append("明细");
    }
    Extra.Streak streak = x.streak();
    if (streak != null) {
      s.append(streak.text());
    }
    String g = streak == null ? f.grain() : null;
    if (g != null) {
      s.append(grain(g));
    }
    if (c != null) {
      s.append(compare(c)).append(shareLast ? "和占比" : "");
    }
    String ranked = x.ranked();
    if (ranked != null) {
      s.append(Extra.rankedText(ranked, f.ascending()));
    }
    limited(s, f, model, g);
    return s.toString();
  }

  /** 数值条件和名次，写在最后。 */
  private static void limited(
      StringBuilder s, QuestionFrame f, SemanticModel model, @Nullable String grain) {
    Extra x = f.extra();
    if (!f.thresholds().isEmpty()) {
      Threshold only = f.thresholds().getFirst();
      boolean plain =
          f.thresholds().size() == 1
              && grain == null
              && f.compare() == null
              && Objects.equals(only.calc(), f.calc())
              && only.metric().equals(f.metrics().getLast());
      s.append(plain ? limit(only, f, model) : "，" + limits(f, model));
    }
    Integer t = f.top();
    if (t != null && x.ranked() != null) {
      s.append("前").append(t).append("名");
    } else if (t != null) {
      if (f.metrics().size() > 1 && !x.ratio()) {
        s.append("，").append(metricName(model, f.metrics().getFirst()));
      }
      s.append(top(t, f.ascending()));
    }
  }

  /** 时间、筛选和分组，写在指标前面。 */
  private static void range(StringBuilder s, QuestionFrame f, SemanticModel model) {
    Extra x = f.extra();
    String time = x.streak() == null ? period(f) : null;
    if (time != null) {
      s.append(time);
    }
    List<String> values = new ArrayList<>();
    f.filters().forEach((d, v) -> values.add(values(model, d, v)));
    s.append(String.join(x.either() ? "或者" : "、", values));
    List<String> without = new ArrayList<>();
    f.excluded().forEach((d, v) -> without.add(values(model, d, v)));
    if (!without.isEmpty()) {
      s.append("不含").append(String.join("、", without));
    }
    if (!x.rows().isEmpty()) {
      s.append(String.join("且", x.rows().stream().map(Extra.RowLimit::text).toList()))
          .append("的")
          .append(x.rows().getFirst().noun());
    }
    f.dimensions().forEach(d -> s.append("按").append(dimName(model, d)));
    if (!s.isEmpty()) {
      s.append("的");
    }
  }

  static String metricName(SemanticModel model, String key) {
    return model.metric(key).map(m -> m.name()).orElse(key);
  }

  static String dimName(SemanticModel model, String key) {
    return model.dimension(key).map(Dimension::name).orElse(key);
  }
}
