package io.staffos.app.store;

import io.staffos.app.config.EnterpriseProperties;
import io.staffos.app.config.EnterpriseProperties.Merge;
import io.staffos.app.config.EnterpriseProperties.Source;
import io.staffos.app.store.FileSources.Limits;
import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.common.Scope;
import io.staffos.datasource.DataSourceRecord;
import io.staffos.datasource.DataSourceService;
import io.staffos.datasource.DataSourceType;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import java.sql.SQLFeatureNotSupportedException;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.Semaphore;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

@Component
public class ExternalSnapshots {
    private static final int LIMIT = 5242880;

    /** 增量合并的快照可以更大，全量核对时接口需要分页。 */
    private static final int MERGED_LIMIT = 52428800;

    private static final DateTimeFormatter SQL_TIME =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss", Locale.ROOT);
    private final SnapshotDrivers drivers;
    private final EnterpriseProperties settings;
    private final FileSources files;
    private final JsonMapper mapper;
    private final SnapshotParts parts;
    private final Clock clock;
    private final Semaphore permits = new Semaphore(2);

    public ExternalSnapshots(
            EnterpriseProperties settings,
            FileSources files,
            JsonMapper mapper,
            SnapshotDrivers drivers,
            SnapshotParts parts,
            Clock clock) {
        this.parts = parts;
        this.clock = clock;
        this.drivers = drivers;
        this.settings = settings;
        this.files = files;
        this.mapper = mapper;
    }

    public record SnapshotOption(String key, String name) {}

    /** 刷新失败的分类。定时任务只记录和通知这里的固定文案，不转述外部服务或驱动的错误。 */
    public enum Reason {
        CONFIG("部署配置缺失、重复、无效，或来源类型与原快照不同"),
        READ("无法读取外部数据，请检查网络、驱动、账号授权、来源服务状态和响应大小"),
        CONTENT("返回的数据为空、格式不符或超过快照上限"),
        COLUMNS("列名、顺序或数据类型与原快照不一致"),
        INTERNAL("平台保存快照时出错，请查看服务日志");

        private final String text;

        Reason(String text) {
            this.text = text;
        }

        public String text() {
            return text;
        }
    }

    /** 带分类的拉取失败，消息供手动操作时显示。 */
    static final class PullException extends BiException {
        private static final long serialVersionUID = 1L;
        private final Reason reason;

        PullException(Reason reason, String message) {
            super(ErrorCode.INVALID_REQUEST, message);
            this.reason = reason;
        }

        Reason reason() {
            return reason;
        }
    }

    /** 该租户的来源配置，配置缺失或重复时为空。 */
    Optional<Source> find(String tenant, String key) {
        var found =
                settings.sources().stream()
                        .filter(s -> tenant.equals(s.tenant()) && key.equals(s.key()))
                        .toList();
        return found.size() == 1 ? Optional.of(found.getFirst()) : Optional.empty();
    }

    Optional<SnapshotParts.State> progress(String key) {
        return parts.state(key);
    }

    List<Source> scheduled() {
        return settings.sources().stream().filter(Source::scheduled).toList();
    }

    public List<SnapshotOption> options(Scope scope, DataSourceType type) {
        return settings.sources().stream()
                .filter(s -> scope.tenant().equals(s.tenant()) && s.type() == type)
                .map(s -> new SnapshotOption(s.key(), s.name()))
                .toList();
    }

    /** 导入或刷新一个快照。设置了增量合并时只取变化的数据，full 或到期时取全量核对。 */
    public DataSourceRecord pull(
            DataSourceService service, Scope scope, String key, long version, boolean full) {
        var source = find(scope.tenant(), key).orElseThrow(() -> config("未找到唯一的快照配置"));
        if (version < 0) {
            throw config("未找到唯一的快照配置");
        }
        if (!permits.tryAcquire()) {
            throw new BiException(ErrorCode.RATE_LIMITED, "正在同步其他数据源，请稍后重试");
        }
        try {
            var merge = source.merge();
            return merge == null
                    ? save(service, scope, source, load(source), version, null)
                    : merged(service, scope, source, merge, version, full);
        } finally {
            permits.release();
        }
    }

    private DataSourceRecord merged(
            DataSourceService service,
            Scope scope,
            Source source,
            Merge merge,
            long version,
            boolean full) {
        var now = clock.instant();
        var merging = new SnapshotMerge(merge);
        var state = version == 0 ? null : parts.state(source.key()).orElse(null);
        var old = state == null ? null : files.merged(service.get(scope.tenant(), source.key()));
        var since = old == null ? null : merging.since(old, LocalDateTime.now(clock));
        boolean all = full || since == null || !state.fullAt().plus(merge.full()).isAfter(now);
        var fetched = load(source, all ? null : since);
        SnapshotMerge.Result result;
        try {
            result = all ? merging.full(old, fetched, since) : merging.changes(old, fetched);
        } catch (PullException ex) {
            throw ex;
        } catch (BiException ex) {
            throw new PullException(Reason.CONTENT, ex.getMessage());
        }
        int rows = result.sheet().rows().size();
        if (rows > Limits.MERGED.rows()
                || (rows + 1) * result.sheet().labels().size() > Limits.MERGED.cells()) {
            throw new PullException(Reason.CONTENT, Limits.MERGED.text());
        }
        var next =
                new SnapshotParts.State(
                        all ? now : state.fullAt(),
                        all ? result.corrected() : state.corrected(),
                        result.changed(),
                        rows);
        return save(service, scope, source, result.sheet(), version, next);
    }

    private DataSourceRecord save(
            DataSourceService service,
            Scope scope,
            Source s,
            FileSources.Sheet sheet,
            long version,
            SnapshotParts.@Nullable State merged) {
        try {
            return files.snapshot(
                    service, scope, s.key(), s.name(), s.type().name(), sheet, version, merged);
        } catch (BiException ex) {
            if (version > 0 && ex.code() == ErrorCode.INVALID_REQUEST) {
                throw new PullException(Reason.COLUMNS, ex.getMessage());
            }
            throw ex;
        }
    }

    FileSources.Sheet load(Source s) {
        return load(s, null);
    }

    /** since 不为空时只取此后变化的数据，可以没有结果。 */
    private FileSources.Sheet load(Source s, @Nullable LocalDateTime since) {
        try {
            return switch (s.type()) {
                case API, CLICKHOUSE -> http(s, since);
                case SQLSERVER, ORACLE, HIVE, MAXCOMPUTE -> database(s, since);
                default -> throw config("不支持的快照类型");
            };
        } catch (PullException ex) {
            throw ex;
        } catch (BiException ex) {
            throw new PullException(Reason.CONTENT, ex.getMessage());
        } catch (JacksonException ex) {
            throw new PullException(Reason.CONTENT, "外部服务返回的内容不是有效的 JSON");
        } catch (IOException | SQLException | RuntimeException ex) {
            throw new PullException(Reason.READ, "读取外部数据失败，请检查地址、驱动、只读账号和返回格式");
        }
    }

    private FileSources.Sheet http(Source s, @Nullable LocalDateTime since) throws IOException {
        var password = Objects.toString(s.password(), "");
        boolean merged = s.merge() != null;
        var limits = merged ? Limits.MERGED : Limits.FILE;
        int bytes = merged ? MERGED_LIMIT : LIMIT;
        if (s.type() == DataSourceType.CLICKHOUSE) {
            var headers =
                    Map.of(
                            "X-ClickHouse-User",
                            Objects.toString(s.username(), "default"),
                            "X-ClickHouse-Key",
                            password,
                            "Content-Type",
                            "text/plain; charset=utf-8");
            var pages = new SnapshotPages(mapper, headers, bytes, limits);
            // 合并的数据量较大，按行返回和解析，避免整棵 JSON 树占用内存
            byte[] query =
                    (select(s, since) + (merged ? " FORMAT JSONEachRow" : " FORMAT JSON"))
                            .getBytes(StandardCharsets.UTF_8);
            return merged
                    ? pages.lines(s.url(), query, since != null)
                    : pages.read(s.url(), query, null, false);
        }
        Map<String, String> headers =
                password.isBlank() ? Map.of() : Map.of("Authorization", "Bearer " + password);
        var url = new StringBuilder(s.url());
        var merge = s.merge();
        if (since != null && merge != null) {
            SnapshotPages.parameter(
                    url,
                    String.valueOf(merge.param()),
                    DateTimeFormatter.ISO_LOCAL_DATE_TIME.format(since));
        }
        return new SnapshotPages(mapper, headers, bytes, limits)
                .read(url.toString(), new byte[0], s.paging(), since != null);
    }

    /** 起始时间由已有数据得出并重新格式化，不会带入来源的原始文本。 */
    private static String select(Source s, @Nullable LocalDateTime since) {
        var merge = s.merge();
        String text = s.query();
        if (since != null && merge != null) {
            text = String.valueOf(merge.query()).replace(Merge.SINCE, SQL_TIME.format(since));
        }
        String sql = Objects.toString(text, "").strip();
        if (!sql.matches("(?is)select\\s+[^;]+")) {
            throw config("快照查询仅支持单条 SELECT");
        }
        return sql;
    }

    private FileSources.Sheet database(Source s, @Nullable LocalDateTime since)
            throws SQLException, IOException {
        String prefix =
                switch (s.type()) {
                    case ORACLE -> "jdbc:oracle:thin:";
                    case SQLSERVER -> "jdbc:sqlserver:";
                    case HIVE -> "jdbc:hive2:";
                    case MAXCOMPUTE -> "jdbc:odps:";
                    default -> throw config("不支持的 JDBC 驱动");
                };
        if (!s.url().startsWith(prefix)) {
            throw config("JDBC 地址与数据源类型不匹配");
        }
        return drivers.read(
                s,
                conn -> {
                    try (var stmt = conn.createStatement()) {
                        try {
                            stmt.setQueryTimeout(30);
                        } catch (SQLFeatureNotSupportedException ignored) {
                            /* 由驱动连接配置限制超时 */
                        }
                        try (var result = stmt.executeQuery(select(s, since))) {
                            return s.merge() == null
                                    ? readRows(result)
                                    : readRows(result, MERGED_LIMIT, Limits.MERGED, since != null);
                        }
                    }
                });
    }

    static FileSources.Sheet readRows(java.sql.ResultSet result) throws SQLException {
        return readRows(result, LIMIT, Limits.FILE, false);
    }

    private static FileSources.Sheet readRows(
            java.sql.ResultSet result, int limit, Limits limits, boolean emptyAllowed)
            throws SQLException {
        var meta = result.getMetaData();
        var rows = new ArrayList<List<String>>();
        var names = new ArrayList<String>();
        for (int i = 1; i <= meta.getColumnCount(); i++) {
            names.add(meta.getColumnLabel(i));
        }
        FileSources.append(rows, names, limits);
        int bytes = 0;
        while (result.next()) {
            var row = new ArrayList<String>();
            for (int i = 1; i <= names.size(); i++) {
                var value = Objects.toString(result.getString(i), "");
                bytes += value.getBytes(StandardCharsets.UTF_8).length;
                if (bytes > limit) {
                    throw invalid("快照超过 " + limit / 1048576 + " MB，请缩小查询范围");
                }
                row.add(value);
            }
            FileSources.append(rows, row, limits);
        }
        return emptyAllowed && rows.size() == 1 ? FileSources.EMPTY : FileSources.validated(rows);
    }

    private static PullException config(String message) {
        return new PullException(Reason.CONFIG, message);
    }

    private static BiException invalid(String message) {
        return new BiException(ErrorCode.INVALID_REQUEST, message);
    }
}
