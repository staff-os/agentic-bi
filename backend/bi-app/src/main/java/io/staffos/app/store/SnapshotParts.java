package io.staffos.app.store;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/** 增量合并快照的数据行。按固定行数分块，刷新时只重写有变化的块。 */
@Component
public class SnapshotParts {
    static final int PART_ROWS = 2000;
    private static final TypeReference<List<List<String>>> ROWS = new TypeReference<>() {};

    private final JdbcClient jdbc;
    private final JsonMapper json;

    public SnapshotParts(JdbcClient jdbc, JsonMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    /**
     * 增量合并的进度。
     *
     * @param fullAt 最近一次全量核对的时间
     * @param corrected 该次核对修正的行数，即增量没有取到的删除和修改
     * @param changed 最近一次刷新新增、更新或删除的行数
     * @param rows 当前行数
     */
    record State(Instant fullAt, int corrected, int changed, int rows) {}

    Optional<State> state(String key) {
        return jdbc.sql(
                        "SELECT full_at,corrected,changed,row_count FROM snapshot_merge WHERE"
                                + " ds_key=?")
                .param(key)
                .query((rs, i) ->
                        new State(
                                rs.getTimestamp(1).toInstant(),
                                rs.getInt(2),
                                rs.getInt(3),
                                rs.getInt(4)))
                .optional();
    }

    void state(String key, State state) {
        jdbc.sql("DELETE FROM snapshot_merge WHERE ds_key=?").param(key).update();
        jdbc.sql(
                        "INSERT INTO snapshot_merge(ds_key,full_at,corrected,changed,row_count)"
                                + " VALUES(?,?,?,?,?)")
                .params(
                        key,
                        Timestamp.from(state.fullAt()),
                        state.corrected(),
                        state.changed(),
                        state.rows())
                .update();
    }

    /** 单条查询读取全部分块，不会混入另一次刷新的内容。 */
    List<List<String>> rows(String key) {
        var result = new ArrayList<List<String>>();
        jdbc.sql("SELECT payload FROM file_source_part WHERE ds_key=? ORDER BY part")
                .param(key)
                .query(rs -> {
                    result.addAll(json.readValue(rs.getString(1), ROWS));
                });
        return result;
    }

    /** 返回重写的块数。 */
    int save(String key, List<List<String>> old, List<List<String>> next) {
        int written = 0;
        int count = parts(next);
        for (int part = 0; part < count; part++) {
            var rows = part(next, part);
            boolean exists = part < parts(old);
            if (exists && rows.equals(part(old, part))) {
                continue;
            }
            String payload = json.writeValueAsString(rows);
            jdbc.sql(
                            exists
                                    ? "UPDATE file_source_part SET payload=? WHERE ds_key=? AND"
                                            + " part=?"
                                    : "INSERT INTO file_source_part(payload,ds_key,part)"
                                            + " VALUES(?,?,?)")
                    .params(payload, key, part)
                    .update();
            written++;
        }
        jdbc.sql("DELETE FROM file_source_part WHERE ds_key=? AND part>=?")
                .params(key, count)
                .update();
        return written;
    }

    void clear(String key) {
        jdbc.sql("DELETE FROM file_source_part WHERE ds_key=?").param(key).update();
        jdbc.sql("DELETE FROM snapshot_merge WHERE ds_key=?").param(key).update();
    }

    private static int parts(List<?> rows) {
        return (rows.size() + PART_ROWS - 1) / PART_ROWS;
    }

    private static List<List<String>> part(List<List<String>> rows, int part) {
        int from = part * PART_ROWS;
        return rows.subList(from, Math.min(from + PART_ROWS, rows.size()));
    }
}
