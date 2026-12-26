package io.staffos.agent.nlq;

import io.staffos.query.protocol.FilterNode;
import io.staffos.query.protocol.SemanticQuery;
import io.staffos.query.protocol.SemanticQuery.Derived;
import io.staffos.query.protocol.TimeSpec;
import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * A limit on a metric, e.g. GMV超过100万, or on something calculated from it, e.g. GMV环比下降超过10%.
 *
 * @param metric metric key, or {@link QuestionFrame#RATIO_COLUMN} for the ratio of two metrics
 * @param op 比较符 gt、gte、lt、lte，单条记录条件另支持 eq
 * @param value the limit in the metric's own unit; 5% is 0.05
 * @param kind what is limited; null for the metric itself
 */
public record Threshold(String metric, String op, BigDecimal value, @Nullable String kind) {
    /** The relative change to the compared period. */
    static final String CHANGE = "change";

    /** The change of a ratio in percentage points. */
    static final String POINTS = "points";

    /** The change of the metric's share in percentage points. */
    static final String SHARE_POINTS = "share_points";

    /** The distance to the average of all groups; the value is 0. */
    static final String VS_AVERAGE = "vs_average";

    /** The part of groups ranked ahead; below 0.1 is 前10%. */
    static final String RANK_TOP = "rank_top";

    /** The part of groups ranked behind; below 0.1 is 后10%. */
    static final String RANK_BOTTOM = "rank_bottom";

    private static final Map<String, String> WORDS =
            Map.of("gt", "超过", "gte", "不低于", "lt", "低于", "lte", "不超过", "eq", "等于");
    private static final Map<String, String> THAN_AVERAGE =
            Map.of("gt", "高于", "gte", "不低于", "lt", "低于", "lte", "不高于");
    private static final BigDecimal WAN = BigDecimal.valueOf(10_000);
    private static final BigDecimal YI = BigDecimal.valueOf(100_000_000);

    public Threshold {
        value = value.stripTrailingZeros();
        if (value.scale() < 0) {
            value = value.setScale(0);
        }
    }

    /** A limit on the metric itself. */
    public Threshold(String metric, String op, BigDecimal value) {
        this(metric, op, value, null);
    }

    /** Whether it needs a comparison with another period. */
    boolean ofChange() {
        return CHANGE.equals(kind) || POINTS.equals(kind) || SHARE_POINTS.equals(kind);
    }

    /** The calculation the metric's name is followed or preceded by, or null. */
    @Nullable String calc() {
        if (SHARE_POINTS.equals(kind)) {
            return QuestionFrame.SHARE;
        }
        return QuestionFrame.SHARE.equals(kind) || QuestionFrame.DAILY.equals(kind) ? kind : null;
    }

    /**
     * The condition in words the parser reads back, without the metric's name.
     *
     * @param percent whether the metric itself is a percentage
     * @param compare 环比 or 同比
     */
    String text(boolean percent, String compare) {
        return text(percent, compare, "");
    }

    /** 单位本身带「万」时不再把数值写成几万，否则读回来会相差一万倍。 */
    static BigDecimal scale(String unit) {
        java.util.regex.Matcher m =
                java.util.regex.Pattern.compile("^(百万|千万|[百千万亿])").matcher(unit);
        if (!m.find()) {
            return BigDecimal.ONE;
        }
        return switch (m.group(1)) {
            case "百" -> BigDecimal.valueOf(100);
            case "千" ->
                    unit.startsWith("千克") || unit.startsWith("千米") || unit.startsWith("千瓦")
                            ? BigDecimal.ONE
                            : BigDecimal.valueOf(1000);
            case "万" -> WAN;
            case "百万" -> BigDecimal.valueOf(1_000_000);
            case "千万" -> BigDecimal.valueOf(10_000_000);
            default -> YI;
        };
    }

    /**
     * @param unit 指标单位；只有自带数量级的单位会写出来
     */
    String text(boolean percent, String compare, String unit) {
        if (VS_AVERAGE.equals(kind)) {
            return THAN_AVERAGE.get(op) + "平均值";
        }
        if (RANK_TOP.equals(kind)) {
            return "前" + percent(value);
        }
        if (RANK_BOTTOM.equals(kind)) {
            return "后" + percent(value);
        }
        if (ofChange()) {
            return compare + change();
        }
        if (percent || QuestionFrame.SHARE.equals(kind)) {
            return WORDS.get(op) + percent(value);
        }
        String number;
        if (kind == null && scale(unit).compareTo(BigDecimal.ONE) > 0) {
            return WORDS.get(op) + plain(value) + unit;
        }
        if (value.abs().compareTo(YI) >= 0) {
            number = plain(value.movePointLeft(8)) + "亿";
        } else if (value.abs().compareTo(WAN) >= 0) {
            number = plain(value.movePointLeft(4)) + "万";
        } else {
            number = plain(value);
        }
        return WORDS.get(op) + number;
    }

    private String change() {
        boolean above = op.startsWith("g");
        if (value.signum() == 0 && !op.endsWith("e")) {
            return above ? "为正" : "为负";
        }
        String size =
                CHANGE.equals(kind)
                        ? percent(value.abs())
                        : plain(value.abs().movePointRight(2)) + "个百分点";
        if (value.signum() > 0 && above) {
            return "增长" + WORDS.get(op) + size;
        }
        if (value.signum() < 0 && !above) {
            return "下降" + (op.equals("lt") ? "超过" : "不低于") + size;
        }
        return WORDS.get(op) + (value.signum() < 0 ? "-" : "") + size;
    }

    private static String percent(BigDecimal v) {
        return plain(v.movePointRight(2)) + "%";
    }

    private static String plain(BigDecimal v) {
        return v.signum() == 0 ? "0" : v.stripTrailingZeros().toPlainString();
    }

    private boolean ofRatio() {
        return QuestionFrame.RATIO_COLUMN.equals(metric);
    }

    /** Whether it is about one of these metrics, or their ratio. */
    boolean on(List<String> metrics) {
        return ofRatio() || metrics.contains(metric);
    }

    /** Whether the condition makes sense when {@code asked} is calculated. */
    boolean fits(@Nullable String asked) {
        if (ofRatio()) {
            return QuestionFrame.RATIO.equals(asked);
        }
        String own = calc();
        return own == null || own.equals(asked);
    }

    /** The result column the condition is on. */
    String column(@Nullable String compare) {
        if (kind == null) {
            return metric;
        }
        if (SHARE_POINTS.equals(kind)) {
            return derived(metric, QuestionFrame.SHARE).name() + "_" + compare + "_diff";
        }
        if (ofChange()) {
            return metric + "_" + compare + (POINTS.equals(kind) ? "_diff" : "");
        }
        return metric + "_" + kind;
    }

    /** The calculated column the query has to bring; null when the result has the column anyway. */
    @Nullable Derived derived() {
        return kind == null || ofChange() ? null : derived(metric, kind);
    }

    static Derived derived(String metric, String function) {
        return new Derived(metric + "_" + function, function + "(" + metric + ")");
    }

    /** The condition as an semq/v1 leaf. */
    FilterNode node(@Nullable String compare) {
        return FilterNode.leaf(column(compare), op, number(value));
    }

    static Number number(BigDecimal value) {
        return value.scale() == 0 && value.precision() < 19
                ? (Number) value.longValueExact()
                : value;
    }

    /** Reads a leaf written as semq/v1; null when it is another kind of condition. */
    static @Nullable Threshold of(FilterNode leaf, SemanticQuery q) {
        String field = leaf.field();
        String op = leaf.op();
        if (field == null
                || op == null
                // 等值这里只用于单条记录的文案，不改变已支持的聚合后条件。
                || "eq".equals(op)
                || !WORDS.containsKey(op)
                || !(leaf.value() instanceof Number number)) {
            return null;
        }
        BigDecimal value = new BigDecimal(number.toString());
        TimeSpec time = q.time();
        List<String> compares = time == null ? List.of() : time.compare();
        String compare = compares.isEmpty() ? null : compares.getFirst();
        for (String kind : java.util.Arrays.asList(null, CHANGE, POINTS)) {
            Threshold t = new Threshold(QuestionFrame.RATIO_COLUMN, op, value, kind);
            if (t.column(compare).equals(field) && (kind == null || compare != null)) {
                return t;
            }
        }
        for (var m : q.metrics()) {
            for (String kind :
                    java.util.Arrays.asList(
                            null,
                            CHANGE,
                            POINTS,
                            SHARE_POINTS,
                            QuestionFrame.SHARE,
                            QuestionFrame.DAILY,
                            VS_AVERAGE,
                            RANK_TOP,
                            RANK_BOTTOM)) {
                Threshold t = new Threshold(m.metric(), op, value, kind);
                if (t.column(compare).equals(field) && t.stands(q, compare)) {
                    return t;
                }
            }
        }
        return null;
    }

    /** Whether the query has the column with this meaning, and the words can say the limit. */
    private boolean stands(SemanticQuery q, @Nullable String compare) {
        if (ofChange()) {
            return compare != null
                    && (!SHARE_POINTS.equals(kind)
                            || q.derived().contains(derived(metric, QuestionFrame.SHARE)));
        }
        Derived d = derived();
        return d == null
                || q.derived().contains(d)
                        && (!VS_AVERAGE.equals(kind) || value.signum() == 0)
                        && (!RANK_TOP.equals(kind) && !RANK_BOTTOM.equals(kind) || op.equals("lt"));
    }

    Map<String, Object> toMap() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("metric", metric);
        m.put("op", op);
        m.put("value", value.toPlainString());
        if (kind != null) {
            m.put("kind", kind);
        }
        return m;
    }

    static List<Threshold> fromMaps(@Nullable Object raw) {
        if (!(raw instanceof List<?> list)) {
            return List.of();
        }
        return list.stream()
                .filter(Map.class::isInstance)
                .map(x -> (Map<?, ?>) x)
                .map(m ->
                        new Threshold(
                                String.valueOf(m.get("metric")),
                                String.valueOf(m.get("op")),
                                new BigDecimal(String.valueOf(m.get("value"))),
                                m.get("kind") instanceof String k ? k : null))
                .toList();
    }
}
