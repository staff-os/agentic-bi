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
  private final JsonMapper json;
  private final LinkedHashMap<String, HikariDataSource> cache =
      new LinkedHashMap<>(16, 0.75f, true);

  public FileSources(JdbcClient jdbc, JsonMapper json) {
    this.jdbc = jdbc;
    this.json = json;
  }

  @Transactional
  public DataSourceRecord upload(
      DataSourceService sources, Scope scope, String key, String name, MultipartFile file) {
    var sheet = parse(file);
    String token = UUID.randomUUID().toString();
    sources.registerFile(scope.tenant(), scope.userId(), key, name, token);
    jdbc.sql("INSERT INTO file_source(ds_key,token,payload) VALUES(?,?,?)")
        .params(key, token, json.writeValueAsString(sheet))
        .update();
    sources.sync(scope.tenant(), key);
    return sources.get(scope.tenant(), key);
  }

  record Sheet(List<String> labels, List<List<String>> rows) {}

  private static BiException invalid(String text) {
    return new BiException(ErrorCode.INVALID_REQUEST, text);
  }

  private static void append(List<List<String>> rows, List<String> row) {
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
    String name = String.valueOf(file.getOriginalFilename()).toLowerCase(Locale.ROOT);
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
    if (rows.size() < 2) {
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

  private static void readExcel(MultipartFile file, java.io.InputStream in, List<List<String>> rows)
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

  private static void checkSize(MultipartFile file) throws IOException {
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
    if (cache.containsKey(token)) {
      return cache.get(token);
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
    cache.put(token, pool);
    if (cache.size() > 8) {
      cache.pollFirstEntry().getValue().close();
    }
    return pool;
  }

  synchronized void evict(String token) {
    var pool = cache.remove(token);
    if (pool != null) {
      pool.close();
    }
  }

  @PreDestroy
  public synchronized void close() {
    cache.values().forEach(HikariDataSource::close);
    cache.clear();
  }
}
