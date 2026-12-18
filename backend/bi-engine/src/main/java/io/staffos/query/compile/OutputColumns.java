package io.staffos.query.compile;

import io.staffos.query.compile.SemanticCompiler.BoundDim;
import io.staffos.query.compile.SemanticCompiler.BoundMetric;
import io.staffos.query.protocol.SemanticQuery;
import io.staffos.query.protocol.SemanticQuery.Derived;
import io.staffos.query.protocol.TimeSpec;
import io.staffos.semantic.model.Enums.Additivity;
import java.util.ArrayList;
import java.util.List;
import org.jspecify.annotations.Nullable;

/** Result column metadata: names, roles, labels and formats. */
final class OutputColumns {
  private OutputColumns() {}

  static boolean usesDiff(BoundMetric m) {
    return m.caliber().isRatio() || m.caliber().additivity() == Additivity.NON_ADDITIVE;
  }

  static List<OutputColumn> outputColumns(
      List<BoundMetric> metrics,
      List<BoundDim> dims,
      @Nullable String grain,
      SemanticQuery q,
      TimeSpec spec) {
    List<OutputColumn> out = new ArrayList<>();
    for (BoundDim d : dims) {
      out.add(
          new OutputColumn(
              d.column(), "dimension", "dim:" + d.dim().key(), d.label(), null, null, null, null));
    }
    if (grain != null) {
      out.add(
          new OutputColumn(
              "period", "time", "time:" + grain, grainLabel(grain), null, null, "date", null));
    }
    for (BoundMetric m : metrics) {
      out.add(metricColumn(m, m.column(), "metric", m.label(), null, m.metric().format()));
    }
    for (Derived d : q.derived()) {
      out.add(
          new OutputColumn(
              d.name(), "derived", "expr:" + d.expr(), d.name(), null, null, "number", null));
    }
    for (String c : spec.compare()) {
      for (BoundMetric m : metrics) {
        String name = usesDiff(m) ? m.column() + "_" + c + "_diff" : m.column() + "_" + c;
        String format = usesDiff(m) ? m.metric().format() : "percent";
        out.add(metricColumn(m, name, "compare", m.label() + " " + compareLabel(c), c, format));
        out.add(
            metricColumn(
                m,
                m.column() + "_" + c + "_prev",
                "compare_base",
                m.label() + " 对比期",
                c,
                m.metric().format()));
      }
    }
    return out;
  }

  static OutputColumn metricColumn(
      BoundMetric m,
      String name,
      String role,
      String label,
      @Nullable String compare,
      String format) {
    return new OutputColumn(
        name,
        role,
        "metric:" + m.metric().key(),
        label,
        m.caliber().id(),
        m.metric().unit(),
        format,
        compare);
  }

  static String grainLabel(String grain) {
    return switch (grain) {
      case "day" -> "日";
      case "week" -> "周";
      case "month" -> "月";
      case "quarter" -> "季度";
      default -> "年";
    };
  }

  static String compareLabel(String c) {
    return switch (c) {
      case "yoy" -> "同比";
      case "mom" -> "月环比";
      case "wow" -> "周环比";
      default -> "日环比";
    };
  }
}
