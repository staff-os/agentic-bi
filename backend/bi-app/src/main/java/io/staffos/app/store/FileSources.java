package io.staffos.app.store;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.common.Scope;
import io.staffos.datasource.DataSourceRecord;
import io.staffos.datasource.DataSourceService;
import jakarta.annotation.PreDestroy;
import java.io.IOException;
import java.io.InputStreamReader;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.zip.ZipInputStream;
import javax.sql.DataSource;
import org.apache.commons.csv.CSVFormat;
import org.apache.poi.ss.usermodel.CellType;
import org.apache.poi.ss.usermodel.DataFormatter;
import org.apache.poi.ss.usermodel.DateUtil;
import org.apache.poi.ss.usermodel.WorkbookFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;
import tools.jackson.databind.json.JsonMapper;

@Component
public class FileSources {
  private final JdbcClient jdbc;
  private final io.staffos.freshness.FreshnessStore freshness;
  private final JsonMapper json;
  private final LinkedHashMap<String, HikariDataSource> cache =
      new LinkedHashMap<>(16, 0.75f, true);

  public FileSources(
      JdbcClient jdbc, JsonMapper json, io.staffos.freshness.FreshnessStore freshness) {
    this.freshness = freshness;
    this.jdbc = jdbc;
    this.json = json;
  }

  @Transactional
  public DataSourceRecord upload(
      DataSourceService sources, Scope scope, String key, String name, MultipartFile file) {
    return create(sources, scope, key, name, parse(file), null);
  }

  @Transactional
  public DataSourceRecord snapshot(
      DataSourceService sources,
      Scope scope,
      String key,
      String name,
      String connector,
      Sheet sheet,
      long version) {
    if (version == 0) {
      return create(sources, scope, key, name, sheet, connector);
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
    replace(key, source.settings().database(), scope.userId(), version, Mode.REPLACE, sheet);
    return sources.get(scope.tenant(), key);
  }

  private DataSourceRecord create(
      DataSourceService sources,
      Scope scope,
      String key,
      String name,
      Sheet sheet,
      String connector) {

    String token = UUID.randomUUID().toString();
    sources.registerFile(
        scope.tenant(),
        scope.userId(),
        key,
        name,
        token,
        connector == null
            ? "上传文件快照"
            : io.staffos.datasource.DataSourceType.valueOf(connector).label() + " 外部快照");
    jdbc.sql("INSERT INTO file_source(ds_key,token,payload,connector) VALUES(?,?,?,?)")
        .params(key, token, json.writeValueAsString(sheet), connector)
        .update();
    freshness.bump(key);
    sources.sync(scope.tenant(), key);
    return sources.get(scope.tenant(), key);
  }

  public java.util.Map<String, io.staffos.datasource.DataSourceType> connectors(String tenant) {
    var result = new java.util.HashMap<String, io.staffos.datasource.DataSourceType>();
    jdbc.sql(
            "SELECT f.ds_key,f.connector FROM file_source f JOIN data_source d ON f.ds_key=d.ds_key WHERE d.tenant=? AND f.connector IS NOT NULL")
        .param(tenant)
        .query(rs -> {
          result.put(
              rs.getString(1), io.staffos.datasource.DataSourceType.valueOf(rs.getString(2)));
        });
    return result;
  }

  public enum Mode {
    APPEND,
    REPLACE
  }

  @Transactional
  public int update(
      DataSourceRecord source, String user, long version, Mode mode, MultipartFile file) {
    if (source.type() != io.staffos.datasource.DataSourceType.FILE
        || source.builtIn()
        || jdbc.sql("SELECT COUNT(*) FROM file_source WHERE ds_key=? AND connector IS NOT NULL")
                .param(source.key())
                .query(Integer.class)
                .single()
            > 0) {
      throw invalid("仅可更新上传的文件源");
    }
    return replace(source.key(), source.settings().database(), user, version, mode, parse(file));
  }

  public record Target(String key, String token, long version) {}

  public List<Target> targets() {
    return jdbc.sql(
            "SELECT f.ds_key,f.token,d.version FROM file_source f JOIN data_source d ON f.ds_key=d.ds_key WHERE f.connector IS NULL")
        .query((rs, i) -> new Target(rs.getString(1), rs.getString(2), rs.getLong(3)))
        .list();
  }

  @Transactional
  public void refresh(Target target, String filename, byte[] data) {
    if (data.length == 0 || data.length > 5242880) {
      throw invalid("请选择不超过 5 MB 的文件");
    }
    var next = parse(new org.springframework.core.io.ByteArrayResource(data), filename);
    replace(target.key(), target.token(), "file-refresh", target.version(), Mode.REPLACE, next);
  }

  private int replace(String key, String token, String user, long version, Mode mode, Sheet next) {
    String payload =
        jdbc.sql("SELECT payload FROM file_source WHERE ds_key=? AND token=?")
            .params(key, token)
            .query(String.class)
            .optional()
            .orElseThrow(() -> invalid("文件源已不存在"));
    Sheet old = json.readValue(payload, Sheet.class);
    if (!old.labels().equals(next.labels())) {
      throw invalid("请保持原表头名称、列数与顺序");
    }
    if (mode == Mode.APPEND) {
      var rows = new ArrayList<>(old.rows());
      rows.addAll(next.rows());
      if (rows.size() > 10000 || (rows.size() + 1) * old.labels().size() > 250000) {
        throw invalid("追加后超过 1 万行或 25 万个单元格");
      }
      next = new Sheet(old.labels(), rows);
    }
    if (old.equals(next)) {
      return old.rows().size();
    }
    for (int i = 0; i < old.labels().size(); i++) {
      if (!type(old, i).equals(type(next, i))) {
        throw invalid("字段「" + old.labels().get(i) + "」的数据类型发生变化，请检查后重新上传");
      }
    }
    int n =
        jdbc.sql(
                "UPDATE data_source SET version=version+1,updated_by=?,updated_at=CURRENT_TIMESTAMP WHERE ds_key=? AND version=?")
            .params(user, key, version)
            .update();
    if (n != 1
        || jdbc.sql(
                    "UPDATE file_source SET payload=?,revision=revision+1 WHERE ds_key=? AND token=?")
                .params(json.writeValueAsString(next), key, token)
                .update()
            != 1) {
      throw new BiException(ErrorCode.CONFLICT, "文件已被其他人更新，请刷新后重试");
    }
    freshness.bump(key);
    return next.rows().size();
  }

  record Sheet(List<String> labels, List<List<String>> rows) {}

  private static BiException invalid(String text) {
    return new BiException(ErrorCode.INVALID_REQUEST, text);
  }

  static void append(List<List<String>> rows, List<String> row) {
    if (row.stream().allMatch(String::isBlank)) {
      return;
    }
    if (row.size() > 100 || rows.size() > 10000 || (rows.size() + 1) * row.size() > 250000) {
      throw invalid("文件最多 100 列、1 万行数据、25 万个单元格");
    }
    if (row.stream().anyMatch(v -> v.length() > 4096 || v.indexOf(0) >= 0)) {
      throw invalid("单元格含非法字符或超过 4096 个字符");
    }
    if (!rows.isEmpty() && row.size() != rows.getFirst().size()) {
      throw invalid("第 " + (rows.size() + 1) + " 行列数与表头不一致");
    }
    rows.add(row);
  }

  static Sheet parse(MultipartFile file) {
    if (file.isEmpty() || file.getSize() > 5242880) {
      throw invalid("请选择不超过 5 MB 的文件");
    }
    return parse(file, String.valueOf(file.getOriginalFilename()));
  }

  private static Sheet parse(org.springframework.core.io.InputStreamSource file, String filename) {
    String name = filename.toLowerCase(Locale.ROOT);
    var rows = new ArrayList<List<String>>();
    try (var in = file.getInputStream()) {
      if (name.endsWith(".csv")) {
        try (var csv =
            CSVFormat.DEFAULT.parse(
                new InputStreamReader(in, StandardCharsets.UTF_8.newDecoder()))) {
          for (var record : csv) {
            append(rows, record.stream().map(String::strip).toList());
          }
        }
      } else if (name.endsWith(".xlsx") || name.endsWith(".xls")) {
        readExcel(file, in, rows);
      } else {
        throw invalid("仅支持 UTF-8 CSV、XLSX 和 XLS");
      }
    } catch (BiException ex) {
      throw ex;
    } catch (IOException | RuntimeException ex) {
      throw invalid("文件读取失败，请检查文件格式、编码和密码保护");
    }
    return validated(rows);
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
    return new Sheet(labels, rows);
  }

  private static void readExcel(
      org.springframework.core.io.InputStreamSource file,
      java.io.InputStream in,
      List<List<String>> rows)
      throws IOException {
    try (var signature = file.getInputStream()) {
      if (signature.read() == 'P') {
        checkSize(file);
      }
    }
    try (var book = WorkbookFactory.create(in)) {
      var fmt = new DataFormatter(Locale.ROOT);
      for (var row : book.getSheetAt(0)) {
        int width = Math.max(row.getLastCellNum(), rows.isEmpty() ? 0 : rows.getFirst().size());
        if (width > 100) {
          throw invalid("最多 100 列");
        }
        List<String> cells = new ArrayList<>();
        for (int i = 0; i < width; i++) {
          var cell = row.getCell(i);
          if (cell != null
              && (cell.getCellType() == CellType.FORMULA || cell.getCellType() == CellType.ERROR)) {
            throw invalid("请将公式和错误单元格转换成值");
          }
          if (cell != null
              && cell.getCellType() == CellType.NUMERIC
              && DateUtil.isCellDateFormatted(cell)) {
            cells.add(cell.getLocalDateTimeCellValue().toLocalDate().toString());
          } else if (cell != null && cell.getCellType() == CellType.NUMERIC) {
            cells.add(
                BigDecimal.valueOf(cell.getNumericCellValue())
                    .stripTrailingZeros()
                    .toPlainString());
          } else {
            cells.add(fmt.formatCellValue(cell).strip());
          }
        }
        append(rows, cells);
      }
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

  private static String type(Sheet sheet, int index) {
    String result = null;
    for (var row : sheet.rows()) {
      String s = row.get(index);
      if (s.isEmpty()) {
        continue;
      }
      String next = "VARCHAR(4096)";
      if (s.matches("-?(0|[1-9][0-9]{0,25})([.][0-9]{1,12})?")) {
        next = "DECIMAL(38,12)";
      } else if (s.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}")) {
        try {
          LocalDate.parse(s);
          next = "DATE";
        } catch (java.time.DateTimeException ex) {
          return "VARCHAR(4096)";
        }
      }
      if (result != null && !result.equals(next)) {
        return "VARCHAR(4096)";
      }
      result = next;
    }
    return result == null ? "VARCHAR(4096)" : result;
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
          "COMMENT ON COLUMN uploaded_data.field_" + (i + 1) + " IS ?", sheet.labels().get(i));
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
            } else if (types.get(i).equals("DATE")) {
              ps.setObject(i + 1, LocalDate.parse(v));
            } else if (types.get(i).startsWith("DECIMAL")) {
              ps.setBigDecimal(i + 1, new BigDecimal(v));
            } else {
              ps.setString(i + 1, v);
            }
          }
        });
  }

  public synchronized DataSource pool(String token) {
    long revision =
        jdbc.sql("SELECT revision FROM file_source WHERE token=?")
            .param(token)
            .query(Long.class)
            .single();
    String cacheKey = token + ":" + revision;
    if (cache.containsKey(cacheKey)) {
      return cache.get(cacheKey);
    }
    String payload =
        jdbc.sql("SELECT payload FROM file_source WHERE token=?")
            .param(token)
            .query(String.class)
            .single();
    HikariConfig config = new HikariConfig();
    config.setJdbcUrl("jdbc:h2:mem:" + UUID.randomUUID() + ";DATABASE_TO_LOWER=TRUE");
    config.setMaximumPoolSize(4);
    config.setMinimumIdle(1);
    config.setMaxLifetime(0);
    HikariDataSource pool = new HikariDataSource(config);
    try {
      load(pool, json.readValue(payload, Sheet.class));
    } catch (RuntimeException ex) {
      pool.close();
      throw new BiException(ErrorCode.INVALID_REQUEST, "文件建表失败，请检查数据类型", ex);
    }
    cache.put(cacheKey, pool);
    if (cache.size() > 8) {
      cache.pollFirstEntry().getValue().close();
    }
    return pool;
  }

  synchronized void evict(String token) {
    cache
        .entrySet()
        .removeIf(entry -> {
          if (!entry.getKey().startsWith(token + ":")) {
            return false;
          }
          entry.getValue().close();
          return true;
        });
  }

  @PreDestroy
  public synchronized void close() {
    cache.values().forEach(HikariDataSource::close);
    cache.clear();
  }
}
