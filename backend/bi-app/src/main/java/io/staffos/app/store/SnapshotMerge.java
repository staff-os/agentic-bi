package io.staffos.app.store;

import io.staffos.app.config.EnterpriseProperties.Merge;
import io.staffos.app.store.ExternalSnapshots.PullException;
import io.staffos.app.store.ExternalSnapshots.Reason;
import io.staffos.app.store.FileSources.Sheet;
import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/** 按主键合并外部快照的变化数据。已有的行保持位置，新行追加在后。 */
final class SnapshotMerge {
    private final Merge merge;

    SnapshotMerge(Merge merge) {
        this.merge = merge;
    }

    /**
     * 合并或核对的结果。
     *
     * @param sheet 合并后的全部数据
     * @param changed 新增、更新和删除的行数
     * @param corrected 全量核对时，增量没有取到的行数
     */
    record Result(Sheet sheet, int changed, int corrected) {}

    /** 本次增量的起始时间：已有数据的最新更新时间减去回看时长。没有可用的时间时为空，应改为全量。 */
    @Nullable LocalDateTime since(Sheet old, LocalDateTime now) {
        int at = updated(old);
        LocalDateTime latest = null;
        for (var row : old.rows()) {
            LocalDateTime time = time(row, at);
            // 明显晚于当前时间的值多为占位，用作起点会漏掉之后的全部变化
            if (time != null
                    && time.isBefore(now.plusDays(1))
                    && (latest == null || time.isAfter(latest))) {
                latest = time;
            }
        }
        return latest == null
                ? null
                : latest.minus(merge.overlap()).truncatedTo(ChronoUnit.SECONDS);
    }

    /** 首次导入或全量核对。since 之前的差异本应由此前的增量取到，计入修正行数。 */
    Result full(@Nullable Sheet old, Sheet next, @Nullable LocalDateTime since) {
        int at = updated(next);
        var rows = index(next);
        if (old == null) {
            return new Result(sheet(next, rows), rows.size(), 0);
        }
        var before = index(old);
        var ordered = new LinkedHashMap<List<String>, List<String>>();
        int changed = 0;
        int corrected = 0;
        for (var key : before.keySet()) {
            var row = rows.get(key);
            if (row == null) {
                changed++;
                corrected++;
            } else {
                ordered.put(key, row);
            }
        }
        ordered.putAll(rows);
        for (var e : ordered.entrySet()) {
            if (!e.getValue().equals(before.get(e.getKey()))) {
                changed++;
                LocalDateTime time = time(e.getValue(), at);
                if (since != null && (time == null || time.isBefore(since))) {
                    corrected++;
                }
            }
        }
        return new Result(sheet(next, ordered), changed, corrected);
    }

    Result changes(Sheet old, Sheet delta) {
        if (delta.rows().isEmpty()) {
            return new Result(old, 0, 0);
        }
        if (!old.labels().equals(delta.labels())) {
            throw new PullException(Reason.COLUMNS, Reason.COLUMNS.text());
        }
        int at = updated(old);
        var rows = index(old);
        int changed = 0;
        for (var e : index(delta).entrySet()) {
            var before = rows.get(e.getKey());
            if (e.getValue().equals(before) || before != null && older(e.getValue(), before, at)) {
                continue;
            }
            rows.put(e.getKey(), e.getValue());
            changed++;
        }
        return new Result(sheet(old, rows), changed, 0);
    }

    private static boolean older(List<String> row, List<String> than, int at) {
        LocalDateTime mine = time(row, at);
        LocalDateTime theirs = time(than, at);
        return mine != null && theirs != null && mine.isBefore(theirs);
    }

    private static Sheet sheet(Sheet like, Map<?, List<String>> rows) {
        return new Sheet(like.labels(), List.copyOf(rows.values()), like.types());
    }

    /** 分页时同一行可能出现两次，内容相同则忽略。内容不同说明主键不唯一，合并会丢数据。 */
    private Map<List<String>, List<String>> index(Sheet sheet) {
        var at = merge.key().stream().map(name -> column(sheet, name)).toList();
        var result = new LinkedHashMap<List<String>, List<String>>();
        for (var row : sheet.rows()) {
            var key = new ArrayList<String>(at.size());
            at.forEach(i -> key.add(row.get(i)));
            if (key.stream().anyMatch(String::isBlank)) {
                throw invalid("主键列存在空值");
            }
            var other = result.put(key, row);
            if (other != null && !other.equals(row)) {
                throw invalid("主键列存在重复值");
            }
        }
        return result;
    }

    private int updated(Sheet sheet) {
        int at = column(sheet, merge.updated());
        if (!FileSources.isTime(sheet, at)) {
            throw new PullException(Reason.CONFIG, "更新时间列需为日期或时间");
        }
        return at;
    }

    private static int column(Sheet sheet, String name) {
        Set<Integer> found = new HashSet<>();
        for (int i = 0; i < sheet.labels().size(); i++) {
            if (sheet.labels().get(i).equalsIgnoreCase(name.strip())) {
                found.add(i);
            }
        }
        if (found.size() != 1) {
            throw new PullException(Reason.CONFIG, "返回的数据中没有配置的主键列或更新时间列");
        }
        return found.iterator().next();
    }

    private static @Nullable LocalDateTime time(List<String> row, int at) {
        String value = row.get(at);
        return value.isBlank() ? null : FileSources.parseTime(value);
    }

    private static BiException invalid(String message) {
        return new BiException(ErrorCode.INVALID_REQUEST, message);
    }
}
