package io.staffos.agent.nlq;

import io.staffos.query.protocol.FilterNode;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * 基础条件之外的要求，全部由 semq/v1 表达并交给编译器校验。
 *
 * @param either 两个维度的筛选满足其一即可（上海或者特来电）
 * @param rows 对单条记录的数值条件（充电量超过50度的订单）
 * @param streak 连续若干期上升或下降
 * @param detail 逐条列出原始记录
 * @param days 只看工作日、休息日或法定节假日
 * @param cutoffPeriod 已截到指定日期的自然周期，供跨轮选择环比单位，不是额外筛选条件
 * @param sorted 逐期或分组列出时按指标排列，不限制条数，{@link #HIGHEST} 或 {@link #LOWEST} 在前
 */
public record Extra(
        boolean either,
        List<RowLimit> rows,
        @Nullable Streak streak,
        @Nullable Detail detail,
        @Nullable String days,
        @Nullable String sorted,
        @Nullable String cutoffPeriod) {
    public Extra(
            boolean either,
            List<RowLimit> rows,
            @Nullable Streak streak,
            @Nullable Detail detail,
            @Nullable String days,
            @Nullable String sorted) {
        this(either, rows, streak, detail, days, sorted, null);
    }

    static final String HIGHEST = "highest";
    static final String LOWEST = "lowest";

    public static final Extra NONE = new Extra(false, List.of(), null, null, null, null);

    public Extra {
        rows = io.staffos.common.Copies.list(rows);
    }

    /**
     * 对单条记录某个字段的限制。
     *
     * @param field 数据集字段
     * @param name 字段名称
     * @param noun 一条记录叫什么，例如订单
     * @param unit 字段单位，可为空
     */
    public record RowLimit(
            String field, String name, String noun, String op, BigDecimal value, String unit) {
        String text() {
            if ("is_null".equals(op)) {
                return name + "为空";
            }
            Threshold limit = new Threshold(field, op, value);
            return Threshold.scale(unit).compareTo(BigDecimal.ONE) > 0
                    ? name + limit.text(false, "", unit)
                    : name + limit.text(false, "") + unit;
        }

        FilterNode node() {
            if ("is_null".equals(op)) {
                return FilterNode.leaf(field, op, true);
            }
            return FilterNode.leaf(field, op, Threshold.number(value));
        }
    }

    /**
     * 连续变化。
     *
     * @param n 连续几期
     * @param grain day、week、month 或 quarter
     */
    public record Streak(int n, boolean falls, String grain) {
        String text() {
            String unit =
                    switch (grain) {
                        case "day" -> "天";
                        case "week" -> "周";
                        case "month" -> "个月";
                        default -> "个季度";
                    };
            return "连续" + n + unit + (falls ? "下降" : "上升");
        }

        String column(String metric) {
            return metric + (falls ? "_falls" : "_rises");
        }

        String expr(String metric) {
            return (falls ? "falls(" : "rises(") + metric + ", " + n + ")";
        }
    }

    /**
     * 明细要列出的内容。
     *
     * @param columns 一并列出的维度
     * @param measure 逐条列出的度量
     */
    public record Detail(List<String> columns, String measure) {
        public Detail {
            columns = io.staffos.common.Copies.list(columns);
        }
    }

    boolean none() {
        return !either
                && rows.isEmpty()
                && streak == null
                && detail == null
                && days == null
                && sorted == null;
    }

    Extra withRows(List<RowLimit> next) {
        return new Extra(either, next, streak, detail, days, sorted, cutoffPeriod);
    }

    Extra withDetail(@Nullable Detail next) {
        return new Extra(either, rows, streak, next, days, sorted, cutoffPeriod);
    }

    Extra withEither(boolean next) {
        return new Extra(next, rows, streak, detail, days, sorted, cutoffPeriod);
    }

    Extra withDays(@Nullable String next) {
        return new Extra(either, rows, streak, detail, next, sorted, cutoffPeriod);
    }

    Extra withSorted(@Nullable String next) {
        return new Extra(either, rows, streak, detail, days, next, cutoffPeriod);
    }

    Extra withCutoff(TimePhrases.@Nullable Range range) {
        return new Extra(
                either,
                rows,
                streak,
                detail,
                days,
                sorted,
                range == null ? null : range.cutoffPeriod());
    }

    Map<String, Object> toMap() {
        Map<String, Object> m = new LinkedHashMap<>();
        if (either) {
            m.put("either", true);
        }
        if (!rows.isEmpty()) {
            List<Map<String, Object>> list = new ArrayList<>();
            for (RowLimit r : rows) {
                Map<String, Object> one = new LinkedHashMap<>();
                one.put("field", r.field());
                one.put("name", r.name());
                one.put("noun", r.noun());
                one.put("op", r.op());
                one.put("value", r.value().toPlainString());
                one.put("unit", r.unit());
                list.add(one);
            }
            m.put("rows", list);
        }
        if (streak != null) {
            m.put(
                    "streak",
                    Map.of("n", streak.n(), "falls", streak.falls(), "grain", streak.grain()));
        }
        if (detail != null) {
            m.put("detail", Map.of("columns", detail.columns(), "measure", detail.measure()));
        }
        if (days != null) {
            m.put("days", days);
        }
        if (sorted != null) {
            m.put("sorted", sorted);
        }
        if (cutoffPeriod != null) {
            m.put("cutoffPeriod", cutoffPeriod);
        }
        return m;
    }

    /** 合并前保存的排名方式，换成 {@link QuestionFrame#by} 的写法。 */
    static @Nullable String oldRanking(@Nullable Object ranked) {
        return switch (String.valueOf(ranked)) {
            case "rate" -> Threshold.CHANGE;
            case "points" -> Threshold.POINTS;
            case "amount" -> QuestionFrame.AMOUNT;
            default -> null;
        };
    }

    static Extra fromMap(@Nullable Object raw) {
        if (!(raw instanceof Map<?, ?> m)) {
            return NONE;
        }
        List<RowLimit> rows = new ArrayList<>();
        if (m.get("rows") instanceof List<?> list) {
            for (Object x : list) {
                if (x instanceof Map<?, ?> r) {
                    rows.add(
                            new RowLimit(
                                    String.valueOf(r.get("field")),
                                    String.valueOf(r.get("name")),
                                    String.valueOf(r.get("noun")),
                                    String.valueOf(r.get("op")),
                                    new BigDecimal(String.valueOf(r.get("value"))),
                                    String.valueOf(r.get("unit"))));
                }
            }
        }
        Streak streak =
                m.get("streak") instanceof Map<?, ?> s && s.get("n") instanceof Number n
                        ? new Streak(
                                n.intValue(),
                                Boolean.TRUE.equals(s.get("falls")),
                                String.valueOf(s.get("grain")))
                        : null;
        Detail detail =
                m.get("detail") instanceof Map<?, ?> d
                                && d.get("columns") instanceof List<?> columns
                        ? new Detail(
                                columns.stream().map(String::valueOf).toList(),
                                String.valueOf(d.get("measure")))
                        : null;
        return new Extra(
                Boolean.TRUE.equals(m.get("either")),
                rows,
                streak,
                detail,
                m.get("days") instanceof String d ? d : null,
                m.get("sorted") instanceof String s ? s : null,
                m.get("cutoffPeriod") instanceof String period ? period : null);
    }
}
