package io.staffos.app.intelligence;

import io.staffos.goal.GoalImport;
import io.staffos.goal.GoalImport.GoalIssue;
import java.io.IOException;
import java.io.StringReader;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.apache.commons.csv.CSVFormat;
import org.jspecify.annotations.Nullable;

/** 不对编码、日期和金额猜测或纠错。只返回行号和原因。 */
final class GoalFiles {
    private GoalFiles() {}

    private static final int MAX_BYTES = 5 * 1024 * 1024;

    static GoalImport.Batch parse(
            YearMonth month, Set<String> members, byte[] lines, byte @Nullable [] curve) {
        var issues = new ArrayList<GoalIssue>();
        var amounts =
                rows(lines, "lines", List.of("orgCode", "parentCode", "amount"), issues).stream()
                        .map(r ->
                                new GoalImport.Input(r.number(), r.code(), r.middle(), r.amount()))
                        .toList();
        List<GoalImport.Day> days =
                curve == null
                        ? List.of()
                        : rows(curve, "curve", List.of("orgCode", "date", "cumulative"), issues)
                                .stream()
                                .map(r ->
                                        new GoalImport.Day(
                                                r.number(), r.code(), r.middle(), r.amount()))
                                .toList();
        return issues.isEmpty()
                ? GoalImport.validate(month, members, amounts, days)
                : GoalImport.failure(issues);
    }

    private record Row(long number, String code, String middle, String amount) {}

    private static List<Row> rows(
            byte[] bytes, String file, List<String> header, List<GoalIssue> issues) {
        if (bytes.length == 0 || bytes.length > MAX_BYTES) {
            issues.add(new GoalIssue(file, 0, "file", "INVALID_SIZE"));
            return List.of();
        }
        var rows = new ArrayList<Row>();
        try {
            String csv =
                    StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
            if (csv.startsWith("\uFEFF")) {
                csv = csv.substring(1);
            }
            try (var parser = CSVFormat.RFC4180.parse(new StringReader(csv))) {
                for (var row : parser) {
                    long number = row.getRecordNumber();
                    if (number == 1) {
                        if (!row.toList().equals(header)) {
                            issues.add(new GoalIssue(file, number, "header", "INVALID_HEADER"));
                            break;
                        }
                    } else if (number > GoalImport.ROW_LIMIT + 1L) {
                        issues.add(new GoalIssue(file, number, "file", "TOO_MANY_ROWS"));
                        break;
                    } else if (row.size() != 3) {
                        issues.add(new GoalIssue(file, number, "columns", "INVALID_COLUMNS"));
                    } else {
                        rows.add(new Row(number, row.get(0), row.get(1), row.get(2)));
                    }
                }
            }
        } catch (IOException | UncheckedIOException invalid) {
            issues.add(new GoalIssue(file, 0, "file", "INVALID_UTF8_CSV"));
        }
        if (rows.isEmpty() && issues.isEmpty()) {
            issues.add(new GoalIssue(file, 0, "rows", "EMPTY"));
        }
        return rows;
    }
}
