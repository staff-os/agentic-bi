package io.staffos.query.compile;

import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.query.compile.SemanticCompiler.BoundMetric;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/**
 * A derived column that divides one metric of the query by another, written {@code
 * ratio(refund_amount, gmv)}. Both are totalled for the row first. Unlike plain arithmetic it knows
 * its label and unit: a percentage when both metrics have the same unit, else e.g. 元/单.
 */
record Ratio(BoundMetric numerator, BoundMetric denominator) {
  private static final String NAME = "\\s*([\\p{L}_][\\p{L}\\p{N}_]*)\\s*";
  private static final Pattern CALL =
      Pattern.compile("\\s*ratio\\s*\\(" + NAME + "," + NAME + "\\)\\s*");

  static boolean matches(String expr) {
    return CALL.matcher(expr).matches();
  }

  /** The ratio in an expression; null for anything else. */
  static @Nullable Ratio parse(String expr, List<BoundMetric> metrics) {
    Matcher m = CALL.matcher(expr);
    if (!m.matches()) {
      return null;
    }
    Ratio r =
        new Ratio(
            OutputExpressions.metric(m.group(1), metrics),
            OutputExpressions.metric(m.group(2), metrics));
    for (BoundMetric bm : List.of(r.numerator, r.denominator)) {
      if (bm.caliber().isRatio() || "percent".equals(bm.metric().format())) {
        throw new BiException(
            ErrorCode.INVALID_QUERY,
            bm.label() + "本身是比率，不能再参与相除",
            Map.of("metric", bm.metric().key()));
      }
    }
    return r;
  }

  String sql(String m) {
    return "("
        + MetricBinding.value(numerator, m, "")
        + " / NULLIF("
        + MetricBinding.value(denominator, m, "")
        + ", 0))";
  }

  OutputColumn column(String name, String source) {
    String above = unit(numerator);
    String below = unit(denominator);
    boolean share = !above.isEmpty() && above.equals(below);
    String label = numerator.label() + "/" + denominator.label();
    if (!share && !above.isEmpty() && !below.isEmpty()) {
      label += "（" + above + "/" + below + "）";
    }
    return new OutputColumn(
        name, "derived", source, label, null, null, share ? "percent" : "number", null);
  }

  private static String unit(BoundMetric m) {
    String unit = m.metric().unit() == null ? "" : m.metric().unit().strip();
    return "CNY".equalsIgnoreCase(unit) ? "元" : unit;
  }
}
