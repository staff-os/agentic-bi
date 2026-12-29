package io.staffos.agent.nlq;

import io.staffos.query.protocol.TimeSpec;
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
                    Map.entry("all_records", "全部记录（按当前状态）"),
                    Map.entry("last_month", "上个月"),
                    Map.entry("this_month", "本月"),
                    Map.entry("last_quarter", "上季度"),
                    Map.entry("this_quarter", "本季度"),
                    Map.entry("last_year", "去年"),
                    Map.entry("ytd", "今年"),
                    Map.entry("yesterday", "昨天"),
                    Map.entry("today", "今天"));

    private static final Map<String, String> SHIFTS =
            Map.of("dod", "日环比", "wow", "周环比", "mom", "月环比");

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

    /** The period as shown to the user: a holiday with its dates, and the kind of day. */
    private static @Nullable String shown(QuestionFrame f) {
        Dates dates = f.dates();
        String time = dates != null ? dates.shown() : range(f.range(), f.n());
        String days = f.extra().days();
        if (days == null) {
            return time;
        }
        return (time == null ? "" : time) + "的" + HolidayPhrases.label(days);
    }

    /** The limits on metrics, e.g. GMV不低于50万，GMV环比下降超过10%. */
    static String limits(QuestionFrame f, SemanticModel model) {
        return ChangeRank.besides(f)
                .map(t -> named(limited(t, f, model), t.calc()) + limit(t, f, model))
                .collect(Collectors.joining("，"));
    }

    /** What a limit is on: a metric, or the ratio of the two. */
    private static String limited(Threshold t, QuestionFrame f, SemanticModel model) {
        return t.metric().equals(QuestionFrame.RATIO_COLUMN)
                ? calc(f, model)
                : metricName(model, t.metric());
    }

    private static String limit(Threshold t, QuestionFrame f, SemanticModel model) {
        boolean percent =
                t.metric().equals(QuestionFrame.RATIO_COLUMN)
                        ? Ratio.sameUnit(f.metrics(), model)
                        : model.metric(t.metric())
                                .filter(m -> "percent".equals(m.format()))
                                .isPresent();
        String unit = model.metric(t.metric()).map(m -> m.unit().strip()).orElse("");
        return t.text(percent, compare(f), unit);
    }

    /** A metric with its calculation: GMV占比, 日均GMV. */
    private static String named(String metric, @Nullable String calc) {
        if (calc == null) {
            return metric;
        }
        return QuestionFrame.SHARE.equals(calc) ? metric + calc(calc) : calc(calc) + metric;
    }

    static String calc(String calc) {
        return switch (calc) {
            case QuestionFrame.SHARE -> "占比";
            case QuestionFrame.RATIO -> "两个指标的比例";
            default -> "日均";
        };
    }

    /** What a frame calculates: 占比, 日均 or 退款金额除以GMV. */
    private static String calc(QuestionFrame f, SemanticModel model) {
        return QuestionFrame.RATIO.equals(f.calc())
                ? metricName(model, f.metrics().getFirst())
                        + "除以"
                        + metricName(model, f.metrics().getLast())
                : calc(Objects.requireNonNull(f.calc()));
    }

    static String grain(String grain) {
        return switch (grain) {
            case "day" -> "日趋势";
            case "month" -> "月趋势";
            case "quarter" -> "季度趋势";
            default -> "周趋势";
        };
    }

    /** 环比 is the default for the period; a rolling range shifted by a unit has to name the unit. */
    static String compare(QuestionFrame f) {
        String compare = String.valueOf(f.compare());
        if ("yoy".equals(compare)) {
            return "同比";
        }
        if (f.rolling() || f.range() == null && f.dates() == null) {
            return SHIFTS.getOrDefault(compare, "环比");
        }
        return "环比";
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
        String time = shown(f);
        if (time != null) {
            out.add("时间：" + (time.startsWith("的") ? time.substring(1) : time));
        }
        if (f.grain() != null) {
            out.add("趋势粒度：" + f.grain());
        }
        String calc = f.calc();
        if (calc != null) {
            out.add("计算：" + calc(f, model) + (QuestionFrame.RATIO.equals(calc) ? "（临时计算）" : ""));
        }
        if (f.compare() != null) {
            out.add("对比：" + (TimeSpec.POP.equals(f.compare()) ? "上一个等长周期" : f.compare()));
        }
        if (ChangeRank.besides(f).findAny().isPresent()) {
            out.add("条件：" + limits(f, model));
        }
        if (f.by() != null) {
            out.add(
                    "排名："
                            + ChangeRank.named(f)
                            + "的前 "
                            + f.top()
                            + " 名（"
                            + ChangeRank.measure(f)
                            + "）");
        } else if (f.top() != null) {
            out.add((f.ascending() ? "后 " : "前 ") + f.top() + " 名");
        }
        if (f.extra().sorted() != null) {
            out.add("排列：" + sorted(f, model) + "的在前");
        }
        return out;
    }

    private static String values(SemanticModel model, String dimension, List<String> values) {
        return model.dimension(dimension)
                .map(d -> String.join("、", values.stream().map(d::text).toList()))
                .orElseGet(() -> String.join("、", values));
    }

    private static String either(QuestionFrame f, SemanticModel model) {
        List<String> parts = new ArrayList<>();
        f.filters().forEach((d, v) -> parts.add(dimName(model, d) + "：" + values(model, d, v)));
        return String.join(" 或 ", parts);
    }

    /** 连续变化和明细的说明，写明比较的时期和方法。 */
    private static List<String> extras(QuestionFrame f, SemanticModel model) {
        List<String> out = new ArrayList<>();
        Extra x = f.extra();
        Extra.Streak streak = x.streak();
        if (streak != null) {
            out.add("条件：" + streak.text() + "，比较最近 " + (streak.n() + 1) + " 个完整周期");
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
            String word = QuestionFrame.RATIO.equals(calc) ? "比例" : calc(calc);
            out.add(new Condition("calc", calc(f, model), "不看" + word));
        }
        String time = shown(f);
        if (time != null) {
            boolean bare = time.startsWith("的");
            out.add(
                    new Condition(
                            "time",
                            bare ? time.substring(1) : time,
                            f.extra().days() == null ? null : "不分工作日"));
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
                        out.add(
                                new Condition(
                                        "filter",
                                        name + "：" + values(model, d, v),
                                        "去掉" + name + "筛选"));
                    });
        }
        f.excluded()
                .forEach((d, v) -> {
                    String name = dimName(model, d);
                    out.add(
                            new Condition(
                                    "filter",
                                    name + "：不含" + values(model, d, v),
                                    "去掉" + name + "筛选"));
                });
        f.extra().rows().forEach(r -> out.add(new Condition("threshold", r.text(), "去掉数值条件")));
        f.dimensions()
                .forEach(d -> {
                    String name = dimName(model, d);
                    out.add(new Condition("dimension", "按" + name + "拆分", "不按" + name + "拆分"));
                });
        String c = f.compare();
        if (c != null) {
            out.add(new Condition("compare", compare(f), "不对比"));
        }
        if (ChangeRank.besides(f).findAny().isPresent()) {
            out.add(new Condition("threshold", limits(f, model), "去掉数值条件"));
        }
        Extra x = f.extra();
        Extra.Streak streak = x.streak();
        if (streak != null) {
            out.add(new Condition("threshold", streak.text(), null));
        }
        if (x.detail() != null) {
            out.add(new Condition("calc", "明细", null));
        }
        Integer t = f.top();
        if (t != null) {
            String label =
                    f.by() == null
                            ? top(t, f.ascending())
                            : ChangeRank.named(f)
                                    + top(t, false)
                                    + "（"
                                    + ChangeRank.measure(f)
                                    + "）";
            out.add(new Condition("top", label, "不排名"));
        }
        if (x.sorted() != null) {
            out.add(new Condition("top", sorted(f, model) + "的在前", "不排名"));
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
        boolean limited = ChangeRank.besides(f).findAny().isPresent();
        boolean ranksShare =
                Threshold.SHARE_POINTS.equals(f.by()) && !limited && f.metrics().size() == 1;
        boolean shareLast = c != null && QuestionFrame.SHARE.equals(calc) && !ranksShare;
        String names =
                String.join("和", f.metrics().stream().map(m -> metricName(model, m)).toList());
        boolean ratio = QuestionFrame.RATIO.equals(calc);
        s.append(ratio ? calc(f, model) : shareLast ? names : named(names, calc));
        if (x.detail() != null) {
            s.append("明细");
        }
        Extra.Streak streak = x.streak();
        if (streak != null) {
            s.append(streak.text());
        }
        s.append(trend(f));
        // 「GMV环比下降最多」已经说了环比，不用再写一遍。
        boolean changes =
                f.by() != null && !limited && (ratio || f.metrics().size() == 1) && !shareLast;
        if (c != null && !changes) {
            s.append(compare(f)).append(shareLast ? "和占比" : "");
        }
        if (limited) {
            s.append(
                    plain(f) ? limit(f.thresholds().getFirst(), f, model) : "，" + limits(f, model));
        }
        ranking(f, model, changes, s);
        return s.append(highest(f, model)).toString();
    }

    /** 按时间先后列出时的趋势粒度，连续变化和按指标排列的说法已经包含粒度。 */
    private static String trend(QuestionFrame f) {
        String g = f.grain();
        return g == null || f.extra().streak() != null || f.extra().sorted() != null
                ? ""
                : grain(g);
    }

    /** 「最高的是哪天」，没有按指标排列各期时为空。 */
    private static String highest(QuestionFrame f, SemanticModel model) {
        String sorted = f.extra().sorted();
        if (sorted == null) {
            return "";
        }
        if (f.grain() == null) {
            return Extra.LOWEST.equals(sorted) ? "，按数值升序排列" : "，按数值降序排列";
        }
        // 前面有对比、数值条件或多个指标时，要写明是哪个指标最高。
        boolean follows =
                f.compare() == null
                        && ChangeRank.besides(f).findAny().isEmpty()
                        && (QuestionFrame.RATIO.equals(f.calc()) || f.metrics().size() == 1);
        return (follows ? end(sorted) : "，" + sorted(f, model))
                + "的是"
                + which(String.valueOf(f.grain()));
    }

    private static String end(String sorted) {
        return Extra.LOWEST.equals(sorted) ? "最低" : "最高";
    }

    /** 逐期列出时排在前面的是哪一端，例如 GMV最高。 */
    private static String sorted(QuestionFrame f, SemanticModel model) {
        String name =
                QuestionFrame.RATIO.equals(f.calc())
                        ? calc(f, model)
                        : metricName(model, f.metrics().getFirst());
        return name + end(String.valueOf(f.extra().sorted()));
    }

    private static String which(String grain) {
        return switch (grain) {
            case "day" -> "哪天";
            case "month" -> "哪个月";
            case "quarter" -> "哪个季度";
            default -> "哪一周";
        };
    }

    /** 时间、筛选和分组，写在指标前面。 */
    private static void range(StringBuilder s, QuestionFrame f, SemanticModel model) {
        Extra x = f.extra();
        String time = x.streak() == null ? period(f) : null;
        if (time != null) {
            s.append(time);
        }
        if (x.days() != null) {
            s.append(HolidayPhrases.label(x.days()));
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

    /** Whether the only limit can follow the metric directly: 上周GMV超过100万. */
    private static boolean plain(QuestionFrame f) {
        Threshold only = f.thresholds().getFirst();
        if (f.thresholds().size() > 1 || f.grain() != null || f.compare() != null) {
            return false;
        }
        return QuestionFrame.RATIO.equals(f.calc())
                ? only.metric().equals(QuestionFrame.RATIO_COLUMN)
                : Objects.equals(only.calc(), f.calc())
                        && only.metric().equals(f.metrics().getLast());
    }

    /**
     * @param follows whether the ranking directly follows the only metric: GMV环比下降最多前5名
     */
    private static void ranking(
            QuestionFrame f, SemanticModel model, boolean follows, StringBuilder s) {
        Integer t = f.top();
        if (t != null) {
            if (f.metrics().size() > 1 && !QuestionFrame.RATIO.equals(f.calc())
                    || f.by() != null && !follows) {
                s.append("，")
                        .append(
                                f.by() != null && QuestionFrame.RATIO.equals(f.calc())
                                        ? calc(f, model)
                                        : metricName(model, f.metrics().getFirst()))
                        .append(Threshold.SHARE_POINTS.equals(f.by()) ? "占比" : "");
            }
            if (f.by() == null) {
                s.append(top(t, f.ascending()));
            } else {
                s.append(ChangeRank.words(f)).append(top(t, false));
                s.append(QuestionFrame.AMOUNT.equals(f.by()) ? "（按变化量）" : "");
            }
        }
    }

    static String metricName(SemanticModel model, String key) {
        return model.metric(key).map(m -> m.name()).orElse(key);
    }

    static String dimName(SemanticModel model, String key) {
        return model.dimension(key).map(Dimension::name).orElse(key);
    }
}
