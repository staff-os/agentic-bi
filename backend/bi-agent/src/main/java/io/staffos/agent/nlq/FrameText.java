package io.staffos.agent.nlq;

import io.staffos.semantic.model.Dimension;
import io.staffos.semantic.model.SemanticModel;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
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
   * @param kind metric, time, grain, filter, dimension, compare, threshold or top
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

  /** The limits on metrics, e.g. GMV不低于50万，GMV不超过100万. */
  static String limits(QuestionFrame f, SemanticModel model) {
    return f.thresholds().stream()
        .map(t -> metricName(model, t.metric()) + limit(t, model))
        .collect(Collectors.joining("，"));
  }

  private static String limit(Threshold t, SemanticModel model) {
    return t.text(model.metric(t.metric()).filter(m -> "percent".equals(m.format())).isPresent());
  }

  static String grain(String grain) {
    return switch (grain) {
      case "day" -> "日趋势";
      case "month" -> "月趋势";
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
    f.filters().forEach((d, v) -> out.add(dimName(model, d) + "：" + String.join("、", v)));
    f.excluded().forEach((d, v) -> out.add(dimName(model, d) + "：不含" + String.join("、", v)));
    f.dimensions().forEach(d -> out.add("按" + dimName(model, d) + "拆分"));
    String time = period(f);
    if (time != null) {
      out.add("时间：" + time);
    }
    if (f.grain() != null) {
      out.add("趋势粒度：" + f.grain());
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

  /** The chips of an answer; filters, splits, comparison and ranking can be taken away. */
  public static List<Condition> conditions(QuestionFrame f, SemanticModel model) {
    List<Condition> out = new ArrayList<>();
    f.metrics().forEach(m -> out.add(new Condition("metric", metricName(model, m), null)));
    String time = period(f);
    if (time != null) {
      out.add(new Condition("time", time, null));
    }
    String g = f.grain();
    if (g != null) {
      out.add(new Condition("grain", grain(g), null));
    }
    f.filters()
        .forEach((d, v) -> {
          String name = dimName(model, d);
          out.add(new Condition("filter", name + "：" + String.join("、", v), "去掉" + name + "筛选"));
        });
    f.excluded()
        .forEach((d, v) -> {
          String name = dimName(model, d);
          out.add(new Condition("filter", name + "：不含" + String.join("、", v), "去掉" + name + "筛选"));
        });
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
    Integer t = f.top();
    if (t != null) {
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
    String time = period(f);
    if (time != null) {
      s.append(time);
    }
    List<String> values = new ArrayList<>();
    f.filters().values().forEach(values::addAll);
    s.append(String.join("、", values));
    List<String> without = new ArrayList<>();
    f.excluded().values().forEach(without::addAll);
    if (!without.isEmpty()) {
      s.append("不含").append(String.join("、", without));
    }
    f.dimensions().forEach(d -> s.append("按").append(dimName(model, d)));
    if (!s.isEmpty()) {
      s.append("的");
    }
    s.append(String.join("和", f.metrics().stream().map(m -> metricName(model, m)).toList()));
    String g = f.grain();
    if (g != null) {
      s.append(grain(g));
    }
    String c = f.compare();
    if (c != null) {
      s.append(compare(c));
    }
    if (!f.thresholds().isEmpty()) {
      Threshold only = f.thresholds().getFirst();
      boolean plain =
          f.thresholds().size() == 1
              && g == null
              && c == null
              && only.metric().equals(f.metrics().getLast());
      s.append(plain ? limit(only, model) : "，" + limits(f, model));
    }
    Integer t = f.top();
    if (t != null) {
      if (f.metrics().size() > 1) {
        s.append("，").append(metricName(model, f.metrics().getFirst()));
      }
      s.append(top(t, f.ascending()));
    }
    return s.toString();
  }

  static String metricName(SemanticModel model, String key) {
    return model.metric(key).map(m -> m.name()).orElse(key);
  }

  static String dimName(SemanticModel model, String key) {
    return model.dimension(key).map(Dimension::name).orElse(key);
  }
}
