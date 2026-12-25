package io.staffos.query.time;

import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.query.time.HolidayCalendar.Day;
import io.staffos.query.time.ResolvedTime.Period;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.regex.Pattern;

/**
 * One year's holidays as an administrator writes them, one line each: {@code
 * 2026-10-01~2026-10-07,放假,国庆节} or {@code 2026-10-10,上班,国庆节}.
 */
public final class HolidayText {
    /** The holidays questions can name, by the words an announcement may use for them. */
    public static final Map<String, String> NAMES =
            Map.ofEntries(
                    Map.entry("元旦", "元旦"),
                    Map.entry("春节", "春节"),
                    Map.entry("清明", "清明节"),
                    Map.entry("清明节", "清明节"),
                    Map.entry("五一", "劳动节"),
                    Map.entry("劳动节", "劳动节"),
                    Map.entry("端午", "端午节"),
                    Map.entry("端午节", "端午节"),
                    Map.entry("中秋", "中秋节"),
                    Map.entry("中秋节", "中秋节"),
                    Map.entry("十一", "国庆节"),
                    Map.entry("国庆", "国庆节"),
                    Map.entry("国庆节", "国庆节"));

    private static final int MAX_LINES = 100;
    private static final Pattern SEPARATOR = Pattern.compile("\\s*[,，\\t]\\s*");
    private static final Pattern TO = Pattern.compile("\\s*[~～至]\\s*");
    private static final Pattern AND = Pattern.compile("\\s*[、+/]\\s*");

    private HolidayText() {}

    /** Reads and checks a year's lines; blank lines and those starting with # are skipped. */
    public static List<Day> parse(int year, String text) {
        Map<LocalDate, Day> days = new LinkedHashMap<>();
        List<String> lines = text.lines().toList();
        if (lines.size() > MAX_LINES) {
            throw invalid("最多 " + MAX_LINES + " 行");
        }
        for (int i = 0; i < lines.size(); i++) {
            String line = lines.get(i).replace("\uFEFF", "").strip();
            if (line.isEmpty() || line.startsWith("#")) {
                continue;
            }
            try {
                for (Day d : line(year, line)) {
                    if (days.putIfAbsent(d.date(), d) != null) {
                        throw invalid(d.date() + " 重复");
                    }
                }
            } catch (BiException e) {
                throw invalid("第 " + (i + 1) + " 行：" + e.getMessage());
            }
        }
        if (days.isEmpty()) {
            throw invalid("没有内容，每行填写日期、放假或上班、节日名称，用逗号分隔");
        }
        List<Day> sorted =
                days.values().stream().sorted(java.util.Comparator.comparing(Day::date)).toList();
        contiguous(year, sorted);
        return sorted;
    }

    /** The lines that {@link #parse} reads back to the same days. */
    public static String format(List<Day> days) {
        List<String> out = new ArrayList<>();
        for (int i = 0; i < days.size(); ) {
            Day first = days.get(i);
            int j = i + 1;
            while (j < days.size()
                    && days.get(j).off() == first.off()
                    && days.get(j).name().equals(first.name())
                    && days.get(j).date().equals(first.date().plusDays(j - i))) {
                j++;
            }
            LocalDate last = days.get(j - 1).date();
            out.add(
                    first.date()
                            + (last.equals(first.date()) ? "" : "~" + last)
                            + (first.off() ? ",放假," : ",上班,")
                            + first.name());
            i = j;
        }
        return String.join("\n", out);
    }

    private static List<Day> line(int year, String line) {
        String[] cells = SEPARATOR.split(line);
        if (cells.length != 3) {
            throw invalid("应为日期、放假或上班、节日名称三项");
        }
        Period p = dates(cells[0]);
        // 元旦假期可能从上一年的 12 月底开始。
        if (p.start().isBefore(LocalDate.of(year - 1, 12, 25)) || p.end().getYear() > year) {
            throw invalid("日期不在 " + year + " 年");
        }
        if (p.days() > 15) {
            throw invalid("一次放假不超过 15 天，请检查起止日期");
        }
        boolean off = cells[1].matches("放假|休|休息");
        if (!off && !cells[1].matches("上班|调休上班|调休|补班|班")) {
            throw invalid("第二项应为“放假”或“上班”");
        }
        TreeSet<String> names = new TreeSet<>();
        for (String name : AND.split(cells[2].strip())) {
            String known = NAMES.get(name);
            if (known == null) {
                throw invalid(
                        "不认识节日“"
                                + name
                                + "”，可填 "
                                + String.join("、", new TreeSet<>(NAMES.values())));
            }
            names.add(known);
        }
        List<Day> out = new ArrayList<>();
        for (LocalDate d = p.start(); !d.isAfter(p.end()); d = d.plusDays(1)) {
            if (!off && d.getDayOfWeek().compareTo(DayOfWeek.FRIDAY) <= 0) {
                throw invalid(d + " 不是周末，不需要标为上班");
            }
            out.add(new Day(year, d, off, String.join("、", names)));
        }
        return out;
    }

    private static Period dates(String cell) {
        String[] ends = TO.split(cell.strip());
        try {
            LocalDate start = LocalDate.parse(ends[0]);
            LocalDate end = ends.length == 1 ? start : LocalDate.parse(ends[1]);
            if (ends.length > 2 || end.isBefore(start)) {
                throw invalid("起止日期不正确");
            }
            return new Period(start, end);
        } catch (DateTimeParseException e) {
            throw invalid("日期应写成 2026-10-01 或 2026-10-01~2026-10-07");
        }
    }

    /** A holiday is asked about as one run of days, so a gap in it is a typing mistake. */
    private static void contiguous(int year, List<Day> days) {
        HolidayCalendar c = new HolidayCalendar(java.util.Set.of(year), days);
        for (String name : new TreeSet<>(NAMES.values())) {
            Period p = c.holiday(name, year);
            long listed = days.stream().filter(d -> d.off() && d.of(name)).count();
            if (p != null && p.days() != listed) {
                throw invalid(name + "的放假日期不连续（" + p.start() + " 至 " + p.end() + "）");
            }
        }
    }

    private static BiException invalid(String message) {
        return new BiException(ErrorCode.INVALID_REQUEST, message);
    }
}
