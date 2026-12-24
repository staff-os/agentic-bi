package io.staffos.query.compile;

import io.staffos.semantic.model.Enums.CaliberStatus;
import io.staffos.semantic.model.MetricCaliber;
import io.staffos.semantic.model.SemanticModel;
import io.staffos.semantic.model.TimePartitionBinding;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;

/**
 * Analyzes metric caliber effective-date timelines and builds deterministic {@code UNION ALL}
 * routing subqueries for table families whose physical table switches on a business date.
 */
public final class CaliberTimeline {

  private CaliberTimeline() {}

  public record CaliberSegment(
      String caliberId,
      int version,
      String dataset,
      @Nullable LocalDate effectiveFrom,
      @Nullable LocalDate effectiveTo,
      String scenario) {}

  public record TimelineAnalysis(
      String metricKey,
      LocalDate queryStart,
      LocalDate queryEnd,
      List<CaliberSegment> segments,
      boolean crossedSwitchBoundary,
      String notice) {
    public TimelineAnalysis {
      segments = segments == null ? List.of() : List.copyOf(segments);
    }
  }

  /**
   * Checks whether {@code [queryStart, queryEnd]} crosses a caliber effective-date switch boundary
   * for {@code metricKey} within {@code model}.
   */
  public static TimelineAnalysis analyze(
      SemanticModel model, String metricKey, LocalDate queryStart, LocalDate queryEnd) {
    List<CaliberSegment> overlapping =
        model.calibersOf(metricKey).stream()
            .filter(c -> c.status() == CaliberStatus.ACTIVE || c.status() == CaliberStatus.RETIRED)
            .filter(c -> c.effectiveFrom() != null || c.effectiveTo() != null)
            .filter(c -> overlaps(c.effectiveFrom(), c.effectiveTo(), queryStart, queryEnd))
            .sorted(Comparator.comparingInt(MetricCaliber::version))
            .map(c ->
                new CaliberSegment(
                    c.id(),
                    c.version(),
                    c.dataset() == null ? "" : c.dataset(),
                    c.effectiveFrom(),
                    c.effectiveTo(),
                    c.scenario() == null ? "" : c.scenario()))
            .toList();

    if (overlapping.size() <= 1) {
      return new TimelineAnalysis(metricKey, queryStart, queryEnd, overlapping, false, "");
    }

    String metricName = model.metric(metricKey).map(m -> m.name()).orElse(metricKey);
    String chain =
        overlapping.stream().map(CaliberSegment::caliberId).collect(Collectors.joining(" → "));
    LocalDate cutover = overlapping.get(1).effectiveFrom();
    String notice =
        "指标「"
            + metricName
            + "」在查询区间 "
            + queryStart
            + "~"
            + queryEnd
            + (cutover == null ? " 跨越多个口径版本" : " 跨越口径切换日 " + cutover)
            + "（"
            + chain
            + "），跨期对比请核对口径差异。";
    return new TimelineAnalysis(metricKey, queryStart, queryEnd, overlapping, true, notice);
  }

  /**
   * Builds a deterministic FROM target for a table family over {@code [queryStart, queryEnd]}.
   *
   * <p>When only one partition overlaps, returns its table name directly (zero overhead). When
   * multiple partitions overlap, builds a bounded {@code UNION ALL} subquery with explicit date
   * predicates per branch.
   */
  public static String resolveTableFamilySource(
      List<TimePartitionBinding> bindings,
      String timeColumn,
      LocalDate queryStart,
      LocalDate queryEnd) {
    List<TimePartitionBinding> active =
        bindings.stream()
            .filter(b -> b.overlaps(queryStart, queryEnd))
            .sorted(
                Comparator.comparing(
                    TimePartitionBinding::effectiveFrom,
                    Comparator.nullsFirst(Comparator.naturalOrder())))
            .toList();
    if (active.isEmpty()) {
      throw new IllegalArgumentException("时间范围 " + queryStart + "~" + queryEnd + " 未匹配任何表族分区绑定");
    }
    if (active.size() == 1) {
      return active.getFirst().targetTable();
    }
    List<String> branches = new ArrayList<>();
    for (TimePartitionBinding b : active) {
      LocalDate from =
          b.effectiveFrom() == null || b.effectiveFrom().isBefore(queryStart)
              ? queryStart
              : b.effectiveFrom();
      LocalDate to =
          b.effectiveTo() == null || b.effectiveTo().isAfter(queryEnd) ? queryEnd : b.effectiveTo();
      branches.add(
          "SELECT * FROM "
              + b.targetTable()
              + " WHERE "
              + timeColumn
              + " >= DATE '"
              + from
              + "' AND "
              + timeColumn
              + " <= DATE '"
              + to
              + "'");
    }
    return "(" + String.join(" UNION ALL ", branches) + ")";
  }

  private static boolean overlaps(
      @Nullable LocalDate effectiveFrom,
      @Nullable LocalDate effectiveTo,
      LocalDate queryStart,
      LocalDate queryEnd) {
    if (effectiveFrom != null && queryEnd.isBefore(effectiveFrom)) {
      return false;
    }
    if (effectiveTo != null && queryStart.isAfter(effectiveTo)) {
      return false;
    }
    return true;
  }
}
