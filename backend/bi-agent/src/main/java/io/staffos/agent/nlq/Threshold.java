package io.staffos.agent.nlq;

import io.staffos.query.protocol.FilterNode;
import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * A limit on the size of a metric, e.g. GMV超过100万.
 *
 * @param metric metric key
 * @param op gt, gte, lt or lte
 * @param value the limit in the metric's own unit; 5% is 0.05
 */
public record Threshold(String metric, String op, BigDecimal value) {
  static final Map<String, String> WORDS =
      Map.of("gt", "超过", "gte", "不低于", "lt", "低于", "lte", "不超过");
  private static final BigDecimal WAN = BigDecimal.valueOf(10_000);
  private static final BigDecimal YI = BigDecimal.valueOf(100_000_000);

  public Threshold {
    value = value.stripTrailingZeros();
    if (value.scale() < 0) {
      value = value.setScale(0);
    }
  }

  /** The condition in words the parser reads back, without the metric's name. */
  String text(boolean percent) {
    String number;
    if (percent) {
      number = plain(value.movePointRight(2)) + "%";
    } else if (value.abs().compareTo(YI) >= 0) {
      number = plain(value.movePointLeft(8)) + "亿";
    } else if (value.abs().compareTo(WAN) >= 0) {
      number = plain(value.movePointLeft(4)) + "万";
    } else {
      number = plain(value);
    }
    return WORDS.get(op) + number;
  }

  private static String plain(BigDecimal v) {
    return v.signum() == 0 ? "0" : v.stripTrailingZeros().toPlainString();
  }

  /** The condition as an sq/1 leaf. */
  FilterNode node() {
    return FilterNode.leaf(
        metric, op, value.scale() == 0 && value.precision() < 19 ? value.longValueExact() : value);
  }

  /** Reads a leaf written as sq/1; null when it is another kind of condition. */
  static @Nullable Threshold of(FilterNode leaf) {
    String field = leaf.field();
    String op = leaf.op();
    return field != null
            && op != null
            && WORDS.containsKey(op)
            && leaf.value() instanceof Number number
        ? new Threshold(field, op, new BigDecimal(number.toString()))
        : null;
  }

  Map<String, Object> toMap() {
    Map<String, Object> m = new LinkedHashMap<>();
    m.put("metric", metric);
    m.put("op", op);
    m.put("value", value.toPlainString());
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
                new BigDecimal(String.valueOf(m.get("value")))))
        .toList();
  }
}
