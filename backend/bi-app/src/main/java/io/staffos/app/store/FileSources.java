package io.staffos.app.store;

import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.common.Scope;
import io.staffos.datasource.DataSourceRecord;
import io.staffos.datasource.DataSourceService;
import jakarta.annotation.PreDestroy;
import java.io.IOException;
import java.io.StringReader;
import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeFormatterBuilder;
import java.time.temporal.ChronoField;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import java.util.zip.ZipInputStream;
import javax.sql.DataSource;
import org.apache.commons.csv.CSVFormat;
import org.apache.poi.ss.usermodel.CellType;
import org.apache.poi.ss.usermodel.DataFormatter;
import org.apache.poi.ss.usermodel.DateUtil;
import org.apache.poi.ss.usermodel.WorkbookFactory;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;
import tools.jackson.databind.json.JsonMapper;

@Component
public class FileSources {
    /** 每个文件源保留的历史内容数量，单份最大约 5 MB。 */
    private static final int KEPT_VERSIONS = 5;

    /** 每个节点在内存中保留的文件表，按数量和单元格总数限制。 */
    private static final int CACHED_POOLS = 8;

    private static final long CACHED_CELLS = 5_000_000;

    private static final String TEXT = "VARCHAR(4096)";
    private static final String NUMBER = "DECIMAL(38,12)";
    private static final String DATE = "DATE";
    private static final String TIMESTAMP = "TIMESTAMP";
    private static final DateTimeFormatter DATE_TIME =
            new DateTimeFormatterBuilder()
                    .appendPattern("yyyy-MM-dd HH:mm:ss")
                    .appendFraction(ChronoField.NANO_OF_SECOND, 0, 3, true)
                    .toFormatter(Locale.ROOT);

    private final JdbcClient jdbc;
    private final io.staffos.freshness.FreshnessStore freshness;
    private final JsonMapper json;
    private final FilePoolCache poolCache = new FilePoolCache(CACHED_POOLS, CACHED_CELLS);
    private final SnapshotParts parts;

    /** 一次读取的数据上限。 */
    record Limits(int rows, int cells, String text) {
        static final Limits FILE = new Limits(10_000, 250_000, "文件最多 100 列、1 万行数据、25 万个单元格");
        static final Limits MERGED = new Limits(100_000, 2_500_000, "快照最多 100 列、10 万行数据、250 万个单元格");
    }

    public FileSources(
            JdbcClient jdbc,
            JsonMapper json,
            io.staffos.freshness.FreshnessStore freshness,
            SnapshotParts parts) {
        this.parts = parts;
        this.freshness = freshness;
        this.jdbc = jdbc;
        this.json = json;
    }

    @Transactional
    public DataSourceRecord upload(
            DataSourceService sources,
            Scope scope,
            String key,
            String name,
            MultipartFile file,
            @Nullable String tab) {
        var content = read(file, tab);
        create(sources, scope, key, name, content.sheet(), null, null);
        describe(key, content);
        return sources.get(scope.tenant(), key);
    }

    /** 保存一次外部快照。merged 不为空时按块保存，并记录合并进度。 */
    @Transactional
    DataSourceRecord snapshot(
            DataSourceService sources,
            Scope scope,
            String key,
            String name,
            String connector,
            Sheet sheet,
            long version,
            SnapshotParts.@Nullable State merged) {
        if (version == 0) {
            return create(sources, scope, key, name, sheet, connector, merged);
        }
        var source = sources.get(scope.tenant(), key);
        if (source.version() != version
                || !jdbc.sql("SELECT connector FROM file_source WHERE ds_key=? AND token=?")
                        .params(key, source.settings().database())
                        .query(String.class)
                        .optional()
                        .filter(connector::equals)
                        .isPresent()) {
            throw new BiException(ErrorCode.CONFLICT, "快照来源或版本不一致，请刷新后重试");
        }
        replace(
                key,
                source.settings().database(),
                scope.userId(),
                version,
                Mode.REPLACE,
                new Content(sheet, merged != null));
        if (merged != null) {
            parts.state(key, merged);
        }
        return sources.get(scope.tenant(), key);
    }

    /** 增量合并快照的当前内容。尚未按块保存时为空，需要先取全量。 */
    @Nullable Sheet merged(DataSourceRecord source) {
        if (parts.state(source.key()).isEmpty()) {
            return null;
        }
        String payload =
                jdbc.sql("SELECT payload FROM file_source WHERE ds_key=?")
                        .param(source.key())
                        .query(String.class)
                        .single();
        return whole(source.key(), json.readValue(payload, Sheet.class));
    }

    /** 按块保存的快照在 payload 中只有表头和列类型。 */
    private Sheet whole(String key, Sheet sheet) {
        return sheet.rows().isEmpty()
                ? new Sheet(sheet.labels(), parts.rows(key), sheet.types())
                : sheet;
    }

    private String payload(Sheet sheet, boolean parted) {
        return json.writeValueAsString(
                parted ? new Sheet(sheet.labels(), List.of(), sheet.types()) : sheet);
    }

    private DataSourceRecord create(
            DataSourceService sources,
            Scope scope,
            String key,
            String name,
            Sheet sheet,
            @Nullable String connector,
            SnapshotParts.@Nullable State merged) {

        String token = UUID.randomUUID().toString();
        sources.registerFile(
                scope.tenant(),
                scope.userId(),
                key,
                name,
                token,
                connector == null
                        ? "上传文件快照"
                        : io.staffos.datasource.DataSourceType.valueOf(connector).label()
                                + " 外部快照");
        jdbc.sql("INSERT INTO file_source(ds_key,token,payload,connector) VALUES(?,?,?,?)")
                .params(key, token, payload(sheet, merged != null), connector)
                .update();
        if (merged != null) {
            parts.save(key, List.of(), sheet.rows());
            parts.state(key, merged);
        }
        freshness.bump(key);
        sources.sync(scope.tenant(), key);
        return sources.get(scope.tenant(), key);
    }

    public java.util.Map<String, io.staffos.datasource.DataSourceType> connectors(String tenant) {
        var result = new java.util.HashMap<String, io.staffos.datasource.DataSourceType>();
        jdbc.sql(
                        "SELECT f.ds_key,f.connector FROM file_source f JOIN data_source d ON"
                                + " f.ds_key=d.ds_key WHERE d.tenant=? AND f.connector IS NOT NULL")
                .param(tenant)
                .query(rs -> {
                    result.put(
                            rs.getString(1),
                            io.staffos.datasource.DataSourceType.valueOf(rs.getString(2)));
                });
        return result;
    }

    public enum Mode {
        APPEND,
        REPLACE
    }

    @Transactional
    public int update(
            DataSourceRecord source,
            String user,
            long version,
            Mode mode,
            MultipartFile file,
            @Nullable String tab) {
        requireUploaded(source);
        String wanted = tab == null || tab.isBlank() ? tab(source.key()) : tab;
        return replace(
                source.key(),
                source.settings().database(),
                user,
                version,
                mode,
                read(file, wanted));
    }

    private void requireUploaded(DataSourceRecord source) {
        if (source.type() != io.staffos.datasource.DataSourceType.FILE
                || source.builtIn()
                || jdbc.sql(
                                        "SELECT COUNT(*) FROM file_source WHERE ds_key=? AND"
                                                + " connector IS NOT NULL")
                                .param(source.key())
                                .query(Integer.class)
                                .single()
                        > 0) {
            throw invalid("仅可更新上传的文件源");
        }
    }

    private @Nullable String tab(String key) {
        return jdbc.sql("SELECT sheet FROM file_source WHERE ds_key=?")
                .param(key)
                .query((rs, i) -> Optional.ofNullable(rs.getString(1)))
                .single()
                .orElse(null);
    }

    /**
     * 上传文件源的当前文件与可恢复的历史内容。
     *
     * @param sheet 读取的工作表，CSV 或升级前导入的文件为空
     * @param fileName 当前内容的文件名
     * @param versions 被替换的内容，从新到旧
     */
    public record FileView(
            @Nullable String sheet, @Nullable String fileName, List<FileVersion> versions) {}

    /**
     * 一份被替换的内容。
     *
     * @param revision 内容版本
     * @param fileName 文件名
     * @param rows 数据行数
     * @param savedBy 当时的导入人
     * @param savedAt 当时的导入时间
     */
    public record FileVersion(
            long revision, @Nullable String fileName, int rows, String savedBy, Instant savedAt) {}

    public FileView describe(DataSourceRecord source) {
        requireUploaded(source);
        var versions =
                jdbc.sql(
                                "SELECT revision,file_name,row_count,saved_by,saved_at FROM"
                                    + " file_source_version WHERE ds_key=? ORDER BY revision DESC")
                        .param(source.key())
                        .query((rs, i) ->
                                new FileVersion(
                                        rs.getLong(1),
                                        rs.getString(2),
                                        rs.getInt(3),
                                        rs.getString(4),
                                        rs.getTimestamp(5).toInstant()))
                        .list();
        return jdbc.sql("SELECT sheet,file_name FROM file_source WHERE ds_key=?")
                .param(source.key())
                .query((rs, i) -> new FileView(rs.getString(1), rs.getString(2), versions))
                .single();
    }

    /** 恢复一份历史内容。当前内容同样进入历史，因此恢复可以撤销。 */
    @Transactional
    public int restore(DataSourceRecord source, String user, long version, long revision) {
        requireUploaded(source);
        var content =
                jdbc.sql(
                                "SELECT payload,file_name FROM file_source_version WHERE ds_key=?"
                                        + " AND revision=?")
                        .params(source.key(), revision)
                        .query((rs, i) ->
                                new Content(
                                        json.readValue(rs.getString(1), Sheet.class),
                                        null,
                                        rs.getString(2),
                                        false))
                        .optional()
                        .orElseThrow(
                                () -> new BiException(ErrorCode.NOT_FOUND, "该历史版本已被清理，请刷新后重试"));
        return replace(
                source.key(), source.settings().database(), user, version, Mode.REPLACE, content);
    }

    public record Target(String key, String token, long version) {}

    public List<Target> targets() {
        return jdbc.sql(
                        "SELECT f.ds_key,f.token,d.version FROM file_source f JOIN data_source d ON"
                                + " f.ds_key=d.ds_key WHERE f.connector IS NULL")
                .query((rs, i) -> new Target(rs.getString(1), rs.getString(2), rs.getLong(3)))
                .list();
    }

    @Transactional
    public void refresh(Target target, String filename, byte[] data) {
        if (data.length == 0 || data.length > 5242880) {
            throw invalid("请选择不超过 5 MB 的文件");
        }
        var next =
                read(
                        new org.springframework.core.io.ByteArrayResource(data),
                        filename,
                        tab(target.key()));
        replace(target.key(), target.token(), "file-refresh", target.version(), Mode.REPLACE, next);
    }

    private int replace(
            String key, String token, String user, long version, Mode mode, Content content) {
        Sheet next = content.sheet();
        Current current =
                jdbc.sql(
                                "SELECT"
                                    + " f.payload,f.revision,f.file_name,f.connector,d.updated_by,d.updated_at"
                                    + " FROM file_source f JOIN data_source d ON d.ds_key=f.ds_key"
                                    + " WHERE f.ds_key=? AND f.token=?")
                        .params(key, token)
                        .query((rs, i) ->
                                new Current(
                                        rs.getString(1),
                                        rs.getLong(2),
                                        rs.getString(3),
                                        rs.getString(4) != null,
                                        rs.getString(5),
                                        rs.getTimestamp(6)))
                        .optional()
                        .orElseThrow(() -> invalid("文件源已不存在"));
        Sheet stored = json.readValue(current.payload(), Sheet.class);
        Sheet old = whole(key, stored);
        if (!old.labels().equals(next.labels())) {
            throw invalid("请保持原表头名称、列数与顺序");
        }
        if (mode == Mode.APPEND) {
            var rows = new ArrayList<>(old.rows());
            rows.addAll(next.rows());
            if (rows.size() > 10000 || (rows.size() + 1) * old.labels().size() > 250000) {
                throw invalid("追加后超过 1 万行或 25 万个单元格");
            }
            next = new Sheet(old.labels(), rows, null);
        }
        next = conform(old, next, content.parted());
        if (old.equals(next)) {
            return old.rows().size();
        }
        int n =
                jdbc.sql(
                                "UPDATE data_source SET"
                                    + " version=version+1,updated_by=?,updated_at=CURRENT_TIMESTAMP"
                                    + " WHERE ds_key=? AND version=?")
                        .params(user, key, version)
                        .update();
        if (n != 1
                || jdbc.sql(
                                        "UPDATE file_source SET payload=?,revision=revision+1 WHERE"
                                                + " ds_key=? AND token=?")
                                .params(payload(next, content.parted()), key, token)
                                .update()
                        != 1) {
            throw new BiException(ErrorCode.CONFLICT, "文件已被其他人更新，请刷新后重试");
        }
        if (content.parted()) {
            parts.save(key, stored.rows().isEmpty() ? old.rows() : List.of(), next.rows());
        } else if (current.external()) {
            parts.clear(key);
        } else {
            keep(key, current, old.rows().size());
            describe(key, content);
        }
        freshness.bump(key);
        return next.rows().size();
    }

    /** 替换前的内容。导入人和时间取自数据源记录，文件源只会因内容更新而修改。 */
    private record Current(
            String payload,
            long revision,
            @Nullable String fileName,
            boolean external,
            String savedBy,
            Timestamp savedAt) {}

    /** 保留被替换的内容，超出数量的最早版本随之清理。 */
    private void keep(String key, Current old, int rows) {
        jdbc.sql(
                        "INSERT INTO"
                            + " file_source_version(ds_key,revision,payload,file_name,row_count,saved_by,saved_at)"
                            + " VALUES(?,?,?,?,?,?,?)")
                .params(
                        key,
                        old.revision(),
                        old.payload(),
                        old.fileName(),
                        rows,
                        old.savedBy(),
                        old.savedAt())
                .update();
        jdbc.sql("DELETE FROM file_source_version WHERE ds_key=? AND revision<=?")
                .params(key, old.revision() - KEPT_VERSIONS)
                .update();
    }

    /** 记录当前内容来自哪个文件。CSV 没有工作表，保留原来的选择。 */
    private void describe(String key, Content content) {
        jdbc.sql("UPDATE file_source SET file_name=?,sheet=COALESCE(?,sheet) WHERE ds_key=?")
                .params(content.fileName(), content.tab(), key)
                .update();
    }

    /**
     * 解析后的文件内容。
     *
     * @param labels 表头
     * @param rows 单元格文本
     * @param types 首次导入时确定的列类型。识别时间之前导入的快照没有这一项，仍按原规则推断，已发布的字段类型不变
     */
    record Sheet(List<String> labels, List<List<String>> rows, @Nullable List<String> types) {}

    /** 检查新数据能否放入原有的列，并沿用原列类型。合并的数据中，全空的列和文本列里的数字不算类型变化。 */
    private static Sheet conform(Sheet old, Sheet next, boolean merged) {
        var rows = next.rows();
        for (int i = 0; i < old.labels().size(); i++) {
            String want = type(old, i);
            String got = infer(next.rows(), i);
            if (want.equals(got)
                    || want.equals(TIMESTAMP) && got.equals(DATE)
                    || want.equals(TEXT) && (merged || got.equals(TIMESTAMP))
                    || merged && blank(next.rows(), i)) {
                continue;
            }
            if (want.equals(DATE) && got.equals(TIMESTAMP)) {
                if (old.types() != null) {
                    throw invalid(
                            "字段「" + old.labels().get(i) + "」原为日期，新数据包含时间。请去掉时间部分，或作为新的数据源重新导入");
                }
                // 旧快照导入时已按日期处理，继续只取日期，避免定时刷新在升级后失败
                rows = datesOnly(rows, i);
                continue;
            }
            throw invalid("字段「" + old.labels().get(i) + "」的数据类型发生变化，请检查后重新上传");
        }
        return new Sheet(old.labels(), rows, old.types());
    }

    private static boolean blank(List<List<String>> rows, int index) {
        return rows.stream().allMatch(row -> row.get(index).isEmpty());
    }

    static final Sheet EMPTY = new Sheet(List.of(), List.of(), null);

    private static List<List<String>> datesOnly(List<List<String>> rows, int index) {
        var result = new ArrayList<List<String>>(rows.size());
        for (var row : rows) {
            var copy = new ArrayList<>(row);
            String value = copy.get(index);
            copy.set(index, value.isEmpty() ? value : value.substring(0, 10));
            result.add(copy);
        }
        return result;
    }

    /** 解析后的内容及其来源。 */
    private record Content(
            Sheet sheet, @Nullable String tab, @Nullable String fileName, boolean parted) {
        Content(Sheet sheet, boolean parted) {
            this(sheet, null, null, parted);
        }
    }

    private static BiException invalid(String text) {
        return new BiException(ErrorCode.INVALID_REQUEST, text);
    }

    static void append(List<List<String>> rows, List<String> row) {
        append(rows, row, Limits.FILE);
    }

    static void append(List<List<String>> rows, List<String> row, Limits limits) {
        if (row.stream().allMatch(String::isBlank)) {
            return;
        }
        if (row.size() > 100
                || rows.size() > limits.rows()
                || (rows.size() + 1) * row.size() > limits.cells()) {
            throw invalid(limits.text());
        }
        if (row.stream().anyMatch(v -> v.length() > 4096 || v.indexOf(0) >= 0)) {
            throw invalid("单元格含非法字符或超过 4096 个字符");
        }
        if (!rows.isEmpty() && row.size() != rows.getFirst().size()) {
            throw invalid("第 " + (rows.size() + 1) + " 行列数与表头不一致");
        }
        rows.add(row);
    }

    static void checkUpload(MultipartFile file) {
        if (file.isEmpty() || file.getSize() > 5242880) {
            throw invalid("请选择不超过 5 MB 的文件");
        }
    }

    static Sheet parse(MultipartFile file) {
        return read(file, null).sheet();
    }

    static Sheet parse(MultipartFile file, @Nullable String tab) {
        return read(file, tab).sheet();
    }

    private static Content read(MultipartFile file, @Nullable String tab) {
        checkUpload(file);
        return read(file, String.valueOf(file.getOriginalFilename()), tab);
    }

    /** 临时文本表格沿用 CSV 的编码、引号转义和行列校验。 */
    static Sheet questionSheet(MultipartFile file, String tab) {
        String name = String.valueOf(file.getOriginalFilename()).toLowerCase(Locale.ROOT);
        if (!name.endsWith(".tsv") && !name.endsWith(".txt")) {
            return parse(file, tab);
        }
        checkUpload(file);
        try (var in = file.getInputStream()) {
            var rows = new ArrayList<List<String>>();
            readText(in, rows, '\t');
            var sheet = validated(rows);
            if (sheet.labels().size() < 2) {
                throw invalid("TXT 和 TSV 需要用制表符分列，请检查表头或另存为 CSV");
            }
            return sheet;
        } catch (BiException ex) {
            throw ex;
        } catch (IOException | RuntimeException ex) {
            throw invalid("文件读取失败，请检查文本格式和编码");
        }
    }

    private static void readText(java.io.InputStream in, List<List<String>> rows, char delimiter)
            throws IOException {
        var format = CSVFormat.DEFAULT.builder().setDelimiter(delimiter).get();
        try (var csv = format.parse(new StringReader(FileParser.decode(in.readAllBytes())))) {
            for (var record : csv) {
                append(rows, record.stream().map(String::strip).toList());
            }
        }
    }

    private static Content read(
            org.springframework.core.io.InputStreamSource file,
            String filename,
            @Nullable String tab) {
        String name = filename.toLowerCase(Locale.ROOT);
        var rows = new ArrayList<List<String>>();
        String used = null;
        try (var in = file.getInputStream()) {
            if (name.endsWith(".csv")) {
                readText(in, rows, ',');
            } else if (name.endsWith(".xlsx") || name.endsWith(".xls")) {
                used = readExcel(file, in, rows, tab);
            } else {
                throw invalid("仅支持 CSV、XLSX 和 XLS");
            }
        } catch (BiException ex) {
            throw ex;
        } catch (IOException | RuntimeException ex) {
            throw invalid("文件读取失败，请检查文件格式、编码和密码保护");
        }
        return new Content(validated(rows), used, shortName(filename), false);
    }

    /** 只保留文件名，去掉浏览器或刷新目录带来的路径。 */
    static String shortName(String filename) {
        String name =
                filename.substring(
                        Math.max(filename.lastIndexOf('/'), filename.lastIndexOf('\\')) + 1);
        return name.length() <= 255 ? name : name.substring(name.length() - 255);
    }

    static Sheet validated(List<List<String>> rows) {
        if (rows.size() < 2 || rows.getFirst().isEmpty()) {
            throw invalid("请提供表头和至少一行数据");
        }
        var labels = rows.removeFirst().stream().map(s -> s.replace("\uFEFF", "").strip()).toList();
        if (labels.stream().anyMatch(v -> v.isEmpty() || v.length() > 100)
                || labels.stream().map(s -> s.toLowerCase(Locale.ROOT)).distinct().count()
                        != labels.size()) {
            throw invalid("表头须非空、唯一且不超过 100 字");
        }
        var types = new ArrayList<String>();
        for (int i = 0; i < labels.size(); i++) {
            types.add(infer(rows, i));
        }
        return new Sheet(labels, rows, types);
    }

    static void checkArchive(org.springframework.core.io.InputStreamSource file)
            throws IOException {
        try (var signature = file.getInputStream()) {
            if (signature.read() == 'P') {
                checkSize(file);
            }
        }
    }

    /** 返回实际读取的工作表名称。 */
    private static String readExcel(
            org.springframework.core.io.InputStreamSource file,
            java.io.InputStream in,
            List<List<String>> rows,
            @Nullable String tab)
            throws IOException {
        checkArchive(file);
        try (var book = WorkbookFactory.create(in)) {
            var fmt = new DataFormatter(Locale.ROOT);
            var sheet = FileParser.pick(book, tab);
            for (var row : sheet) {
                int width =
                        Math.max(row.getLastCellNum(), rows.isEmpty() ? 0 : rows.getFirst().size());
                if (width > 100) {
                    throw invalid("最多 100 列");
                }
                List<String> cells = new ArrayList<>();
                for (int i = 0; i < width; i++) {
                    var cell = row.getCell(i);
                    var kind = FileParser.kind(cell);
                    if (cell != null
                            && kind == CellType.NUMERIC
                            && DateUtil.isCellDateFormatted(cell)) {
                        cells.add(dateText(cell.getLocalDateTimeCellValue()));
                    } else if (cell != null && kind == CellType.NUMERIC) {
                        cells.add(FileParser.number(cell));
                    } else {
                        cells.add(FileParser.text(cell, fmt));
                    }
                }
                append(rows, cells);
            }
            return sheet.getSheetName();
        }
    }

    private static void checkSize(org.springframework.core.io.InputStreamSource file)
            throws IOException {
        try (var zip = new ZipInputStream(file.getInputStream())) {
            int count = 0;
            long bytes = 0;
            byte[] buf = new byte[8192];
            while (zip.getNextEntry() != null) {
                if (++count > 500) {
                    throw invalid("工作簿结构过于复杂");
                }
                int n;
                while ((n = zip.read(buf)) != -1) {
                    bytes += n;
                    if (bytes > 24 * 1024 * 1024) {
                        throw invalid("工作簿解压后超过 24 MB");
                    }
                }
            }
        }
    }

    /** 零点按日期书写，其他时刻保留时间。 */
    private static String dateText(LocalDateTime value) {
        return value.toLocalTime().equals(LocalTime.MIDNIGHT)
                ? value.toLocalDate().toString()
                : DATE_TIME.format(value);
    }

    private static String type(Sheet sheet, int index) {
        var types = sheet.types();
        if (types != null) {
            return types.get(index);
        }
        String inferred = infer(sheet.rows(), index);
        return inferred.equals(TIMESTAMP) ? TEXT : inferred;
    }

    private static String infer(List<List<String>> rows, int index) {
        String result = null;
        for (var row : rows) {
            String s = row.get(index);
            if (s.isEmpty()) {
                continue;
            }
            String next = TEXT;
            if (s.matches("-?(0|[1-9][0-9]{0,25})([.][0-9]{1,12})?")) {
                next = NUMBER;
            } else if (s.matches(
                    "[0-9]{4}-[0-9]{2}-[0-9]{2}(["
                            + " T][0-9]{2}:[0-9]{2}(:[0-9]{2}([.][0-9]{1,6})?)?)?")) {
                try {
                    parseTime(s);
                    next = s.length() == 10 ? DATE : TIMESTAMP;
                } catch (java.time.DateTimeException ex) {
                    return TEXT;
                }
            }
            if (result == null || result.equals(next)) {
                result = next;
            } else if (time(result) && time(next)) {
                result = TIMESTAMP;
            } else {
                return TEXT;
            }
        }
        return result == null ? TEXT : result;
    }

    private static boolean time(String type) {
        return type.equals(DATE) || type.equals(TIMESTAMP);
    }

    static boolean isTime(Sheet sheet, int index) {
        return time(type(sheet, index));
    }

    static LocalDateTime parseTime(String s) {
        return s.length() == 10
                ? LocalDate.parse(s).atStartOfDay()
                : LocalDateTime.parse(s.replace(' ', 'T'));
    }

    // 仅用系统生成的标识符建表，用户表头保留为列注释。
    private static void load(DataSource pool, Sheet sheet) {
        List<String> defs = new ArrayList<>();
        List<String> types = new ArrayList<>();
        for (int i = 0; i < sheet.labels().size(); i++) {
            String t = type(sheet, i);
            types.add(t);
            defs.add("field_" + (i + 1) + " " + t);
        }
        JdbcTemplate db = new JdbcTemplate(pool);
        db.execute("CREATE TABLE uploaded_data(" + String.join(",", defs) + ")");
        for (int i = 0; i < defs.size(); i++) {
            db.update(
                    "COMMENT ON COLUMN uploaded_data.field_" + (i + 1) + " IS ?",
                    sheet.labels().get(i));
        }
        String markers = String.join(",", java.util.Collections.nCopies(defs.size(), "?"));
        db.batchUpdate(
                "INSERT INTO uploaded_data VALUES(" + markers + ")",
                sheet.rows(),
                250,
                (ps, row) -> {
                    for (int i = 0; i < row.size(); i++) {
                        String v = row.get(i);
                        if (v.isEmpty()) {
                            ps.setObject(i + 1, null);
                        } else if (types.get(i).equals(DATE)) {
                            ps.setObject(i + 1, LocalDate.parse(v));
                        } else if (types.get(i).equals(TIMESTAMP)) {
                            ps.setObject(i + 1, parseTime(v));
                        } else if (types.get(i).equals(NUMBER)) {
                            ps.setBigDecimal(i + 1, new BigDecimal(v));
                        } else {
                            ps.setString(i + 1, v);
                        }
                    }
                });
    }

    public DataSource pool(String token) {
        var privateFile = token.startsWith("upload:") ? QuestionFiles.authorizedSheet(token) : null;
        long revision =
                privateFile != null
                        ? 1
                        : jdbc.sql("SELECT revision FROM file_source WHERE token=?")
                                .param(token)
                                .query(Long.class)
                                .single();
        var sheetRef = new java.util.concurrent.atomic.AtomicReference<Sheet>();
        return poolCache.getOrLoad(
                token,
                revision,
                () -> {
                    Sheet sheet =
                            privateFile != null
                                    ? privateFile.get()
                                    : jdbc.sql(
                                                    "SELECT ds_key,payload FROM file_source WHERE"
                                                            + " token=?")
                                            .param(token)
                                            .query((rs, i) ->
                                                    whole(
                                                            rs.getString(1),
                                                            json.readValue(
                                                                    rs.getString(2), Sheet.class)))
                                            .single();
                    sheetRef.set(sheet);
                    return (long) sheet.rows().size() * sheet.labels().size();
                },
                pool -> {
                    load(pool, sheetRef.get());
                    if (privateFile != null) {
                        new JdbcTemplate(pool)
                                .execute(
                                        "ALTER TABLE uploaded_data ADD file_row INT DEFAULT 1 NOT"
                                                + " NULL");
                    }
                });
    }

    void evict(String token) {
        poolCache.evict(token);
    }

    @PreDestroy
    public void close() {
        poolCache.close();
    }
}
