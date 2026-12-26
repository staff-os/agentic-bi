package io.staffos.goal;

import io.staffos.common.Hashing;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Pattern;

/** 只接受完整的月度批次。父项是组织目录全体叶节点的汇总，不能与子项相加。 */
public final class GoalImport {
    public static final int ROW_LIMIT = 10000;
    private static final Pattern CODE = Pattern.compile("[\\p{L}\\p{N}_][\\p{L}\\p{N}_.-]{0,95}");
    private static final Pattern AMOUNT = Pattern.compile("[0-9]{1,22}(?:\\.[0-9]{1,2})?");

    private GoalImport() {}

    public record GoalIssue(String file, long row, String field, String code) {}

    public record Input(long row, String orgCode, String parentCode, String amount) {}

    public record Day(long row, String orgCode, String date, String cumulative) {}

    public record GoalLine(String orgCode, String parentCode, BigDecimal amount) {}

    public record Batch(
            List<GoalLine> lines,
            Map<String, Map<LocalDate, BigDecimal>> curves,
            Map<String, BigDecimal> unallocated,
            String digest,
            List<GoalIssue> errors) {
        public boolean valid() {
            return errors.isEmpty();
        }
    }

    public static boolean validCode(String code) {
        return code != null && CODE.matcher(code).matches();
    }

    public static Batch validate(
            YearMonth month, Set<String> members, List<Input> input, List<Day> days) {
        List<GoalIssue> issues = new ArrayList<>();
        if (input.isEmpty() || input.size() > ROW_LIMIT || days.size() > ROW_LIMIT) {
            return failure(List.of(new GoalIssue("batch", 0, "rows", "INVALID_SIZE")));
        }
        Map<String, GoalLine> lines = new TreeMap<>();
        Map<String, Long> index = new TreeMap<>();
        for (Input row : input) {
            String code = row.orgCode();
            if (!validCode(code) || (!row.parentCode().isEmpty() && !validCode(row.parentCode()))) {
                issues.add(new GoalIssue("lines", row.row(), "orgCode", "INVALID_CODE"));
            } else if (!AMOUNT.matcher(row.amount()).matches()) {
                issues.add(new GoalIssue("lines", row.row(), "amount", "INVALID_AMOUNT"));
            } else if (index.putIfAbsent(code, row.row()) != null) {
                issues.add(new GoalIssue("lines", row.row(), "orgCode", "DUPLICATE"));
            } else {
                lines.put(
                        code,
                        new GoalLine(
                                code, row.parentCode(), new BigDecimal(row.amount()).setScale(2)));
            }
        }
        if (!issues.isEmpty()) {
            return failure(issues);
        }
        var residue = verifyTree(members, lines, index, issues);
        var curves = verifyCurves(month, days, lines, index, issues);
        if (!issues.isEmpty()) {
            return failure(issues);
        }
        String digest = Hashing.sha256(month + "|" + lines + "|" + curves);
        return new Batch(
                List.copyOf(lines.values()), Map.copyOf(curves), residue, digest, List.of());
    }

    public static Batch failure(List<GoalIssue> issues) {
        return new Batch(List.of(), Map.of(), Map.of(), "", issues.stream().limit(100).toList());
    }

    private static Map<String, BigDecimal> verifyTree(
            Set<String> members,
            Map<String, GoalLine> lines,
            Map<String, Long> index,
            List<GoalIssue> issues) {
        Map<String, BigDecimal> assigned = new TreeMap<>();
        for (GoalLine line : lines.values()) {
            String parent = line.parentCode();
            if (!parent.isEmpty()) {
                var root = lines.get(parent);
                if (root == null || !root.parentCode().isEmpty() || members.contains(parent)) {
                    issues.add(
                            new GoalIssue(
                                    "lines",
                                    index.get(line.orgCode()),
                                    "parentCode",
                                    "INVALID_PARENT"));
                }
                assigned.merge(parent, line.amount(), BigDecimal::add);
            }
        }
        for (GoalLine line : lines.values()) {
            if (!members.contains(line.orgCode()) && !assigned.containsKey(line.orgCode())) {
                issues.add(
                        new GoalIssue(
                                "lines", index.get(line.orgCode()), "orgCode", "UNKNOWN_ORG"));
            }
        }
        if (!issues.isEmpty() || assigned.isEmpty()) {
            return Map.of();
        }
        if (assigned.size() != 1
                || !lines.keySet().containsAll(members)
                || members.stream().anyMatch(k -> lines.get(k).parentCode().isEmpty())) {
            issues.add(new GoalIssue("lines", 0, "parentCode", "INCOMPLETE_TREE"));
            return Map.of();
        }
        var allocation = assigned.entrySet().iterator().next();
        var parent = allocation.getKey();
        var difference = lines.get(parent).amount().subtract(allocation.getValue());
        if (difference.signum() < 0) {
            issues.add(new GoalIssue("lines", index.get(parent), "amount", "OVER_ALLOCATED"));
        }
        return Map.of(parent, difference);
    }

    private static Map<String, Map<LocalDate, BigDecimal>> verifyCurves(
            YearMonth month,
            List<Day> days,
            Map<String, GoalLine> lines,
            Map<String, Long> index,
            List<GoalIssue> issues) {
        Map<String, Map<LocalDate, BigDecimal>> curves = new TreeMap<>();
        for (Day row : days) {
            if (!lines.containsKey(row.orgCode())) {
                issues.add(new GoalIssue("curve", row.row(), "orgCode", "UNKNOWN_ORG"));
                continue;
            }
            if (!AMOUNT.matcher(row.cumulative()).matches()) {
                issues.add(new GoalIssue("curve", row.row(), "cumulative", "INVALID_AMOUNT"));
                continue;
            }
            try {
                var date = LocalDate.parse(row.date());
                var points = curves.computeIfAbsent(row.orgCode(), k -> new TreeMap<>());
                if (!month.equals(YearMonth.from(date))) {
                    issues.add(new GoalIssue("curve", row.row(), "date", "OUTSIDE_MONTH"));
                } else if (points.putIfAbsent(date, new BigDecimal(row.cumulative()).setScale(2))
                        != null) {
                    issues.add(new GoalIssue("curve", row.row(), "date", "DUPLICATE"));
                }
            } catch (DateTimeParseException e) {
                issues.add(new GoalIssue("curve", row.row(), "date", "INVALID_DATE"));
            }
        }
        for (var entry : curves.entrySet()) {
            var points = entry.getValue();
            BigDecimal prev = BigDecimal.ZERO;
            boolean ordered = true;
            for (var amount : points.values()) {
                if (amount.compareTo(prev) < 0) {
                    ordered = false;
                }
                prev = amount;
            }
            if (!ordered
                    || points.size() != month.lengthOfMonth()
                    || prev.compareTo(lines.get(entry.getKey()).amount()) != 0) {
                issues.add(
                        new GoalIssue(
                                "lines",
                                index.get(entry.getKey()),
                                "orgCode",
                                "INCOMPLETE_OR_INVALID_CURVE"));
            }
        }
        return curves;
    }
}
