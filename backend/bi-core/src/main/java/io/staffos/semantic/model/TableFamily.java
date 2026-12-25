package io.staffos.semantic.model;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;

/**
 * 按业务日期切换的一组同结构底表。每段对应一张物理表和起止日期（含两端），日期取自数据集的主时间字段。各段不得重叠，段与段之间不得留空。
 *
 * @param segments 各段，按开始日期排序
 * @param columns 数据集会从底表读取的列，合并时只取这些列
 */
public record TableFamily(List<TimePartitionBinding> segments, List<String> columns) {
    private static final Comparator<TimePartitionBinding> BY_START =
            Comparator.comparing(
                    TimePartitionBinding::effectiveFrom,
                    Comparator.nullsFirst(Comparator.naturalOrder()));

    public TableFamily {
        segments = segments == null ? List.of() : segments.stream().sorted(BY_START).toList();
        columns = columns == null ? List.of() : List.copyOf(columns);
    }

    /** 各段使用的物理表，去掉重复。 */
    public List<String> tables() {
        List<String> out = new ArrayList<>();
        for (TimePartitionBinding s : segments) {
            if (out.stream().noneMatch(t -> t.equalsIgnoreCase(s.targetTable()))) {
                out.add(s.targetTable());
            }
        }
        return out;
    }

    /** 与区间有交集的各段。 */
    public List<TimePartitionBinding> overlapping(LocalDate start, LocalDate end) {
        return segments.stream().filter(s -> s.overlaps(start, end)).toList();
    }

    /** 列名是否在取数范围内，不区分大小写。 */
    public boolean reads(String column) {
        return columns.stream().anyMatch(c -> c.equalsIgnoreCase(column));
    }

    /**
     * 区间中没有底表覆盖的部分，例如 {@code 2023-12-01 至 2023-12-31}。全部覆盖时返回空。
     *
     * @param start 开始日期
     * @param end 结束日期，包含当天
     */
    public List<String> uncovered(LocalDate start, LocalDate end) {
        List<String> out = new ArrayList<>();
        LocalDate next = start;
        for (TimePartitionBinding s : overlapping(start, end)) {
            LocalDate from = s.effectiveFrom();
            LocalDate to = s.effectiveTo();
            if (from != null && from.isAfter(next)) {
                out.add(range(next, from.minusDays(1)));
            }
            if (to == null || !to.isBefore(end)) {
                return out;
            }
            next = to.plusDays(1);
        }
        out.add(range(next, end));
        return out;
    }

    /** 各段日期的问题，每条说明一处；没有问题时返回空。 */
    public static List<String> problems(List<TimePartitionBinding> segments) {
        List<String> out = new ArrayList<>();
        if (segments.size() < 2) {
            out.add("分段底表至少需要两段");
        }
        for (TimePartitionBinding s : segments) {
            LocalDate from = s.effectiveFrom();
            LocalDate to = s.effectiveTo();
            if (from != null && to != null && to.isBefore(from)) {
                out.add("表 " + s.targetTable() + " 的结束日期 " + to + " 早于开始日期 " + from);
            }
        }
        if (!out.isEmpty()) {
            return out;
        }
        List<TimePartitionBinding> sorted = segments.stream().sorted(BY_START).toList();
        for (int i = 1; i < sorted.size(); i++) {
            LocalDate end = sorted.get(i - 1).effectiveTo();
            LocalDate start = sorted.get(i).effectiveFrom();
            String pair = sorted.get(i - 1).targetTable() + " 与 " + sorted.get(i).targetTable();
            if (end == null || start == null || !start.isAfter(end)) {
                out.add(pair + " 的日期重叠，同一天只能对应一张表");
            } else if (start.isAfter(end.plusDays(1))) {
                out.add(
                        pair
                                + " 之间缺少 "
                                + range(end.plusDays(1), start.minusDays(1))
                                + " 的底表，这段日期会取不到数据");
            }
        }
        return out;
    }

    /** 一段的日期范围，例如 {@code 2026-06-01 起}。 */
    public static String dates(@Nullable LocalDate from, @Nullable LocalDate to) {
        if (from == null) {
            return to == null ? "全部日期" : "至 " + to;
        }
        return to == null ? from + " 起" : range(from, to);
    }

    /** 各段的表名与日期，用于血缘。 */
    public static String describe(List<TimePartitionBinding> segments) {
        return segments.stream()
                .map(s -> s.targetTable() + "（" + dates(s.effectiveFrom(), s.effectiveTo()) + "）")
                .collect(Collectors.joining("、"));
    }

    private static String range(LocalDate from, LocalDate to) {
        return from.equals(to) ? from.toString() : String.format(Locale.ROOT, "%s 至 %s", from, to);
    }
}
