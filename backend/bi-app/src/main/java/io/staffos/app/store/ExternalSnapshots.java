package io.staffos.app.store;

import io.staffos.app.config.EnterpriseProperties;
import io.staffos.app.config.EnterpriseProperties.Source;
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
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.Semaphore;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

@Component
public class ExternalSnapshots {
  private static final int LIMIT = 5242880;
  private final SnapshotDrivers drivers;
  private final EnterpriseProperties settings;
  private final FileSources files;
  private final JsonMapper mapper;
  private final Semaphore permits = new Semaphore(2);

  public ExternalSnapshots(
      EnterpriseProperties settings,
      FileSources files,
      JsonMapper mapper,
      SnapshotDrivers drivers) {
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

  List<Source> scheduled() {
    return settings.sources().stream().filter(Source::scheduled).toList();
  }

  public List<SnapshotOption> options(Scope scope, DataSourceType type) {
    return settings.sources().stream()
        .filter(s -> scope.tenant().equals(s.tenant()) && s.type() == type)
        .map(s -> new SnapshotOption(s.key(), s.name()))
        .toList();
  }

  public DataSourceRecord pull(DataSourceService service, Scope scope, String key, long version) {
    var matches =
        settings.sources().stream()
            .filter(s -> scope.tenant().equals(s.tenant()) && key.equals(s.key()))
            .toList();
    if (matches.size() != 1 || version < 0) {
      throw config("未找到唯一的快照配置");
    }
    var source = matches.getFirst();
    if (!permits.tryAcquire()) {
      throw new BiException(ErrorCode.RATE_LIMITED, "正在同步其他数据源，请稍后重试");
    }
    try {
      var sheet = load(source);
      return save(service, scope, source, sheet, version);
    } finally {
      permits.release();
    }
  }

  private DataSourceRecord save(
      DataSourceService service, Scope scope, Source s, FileSources.Sheet sheet, long version) {
    try {
      return files.snapshot(service, scope, s.key(), s.name(), s.type().name(), sheet, version);
    } catch (BiException ex) {
      if (version > 0 && ex.code() == ErrorCode.INVALID_REQUEST) {
        throw new PullException(Reason.COLUMNS, ex.getMessage());
      }
      throw ex;
    }
  }

  FileSources.Sheet load(Source s) {
    try {
      return switch (s.type()) {
        case API, CLICKHOUSE -> http(s);
        case SQLSERVER, ORACLE, HIVE, MAXCOMPUTE -> database(s);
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

  private FileSources.Sheet http(Source s) throws IOException {
    boolean click = s.type() == DataSourceType.CLICKHOUSE;
    var password = Objects.toString(s.password(), "");
    Map<String, String> headers =
        click
            ? Map.of(
                "X-ClickHouse-User",
                Objects.toString(s.username(), "default"),
                "X-ClickHouse-Key",
                password,
                "Content-Type",
                "text/plain; charset=utf-8")
            : password.isBlank() ? Map.of() : Map.of("Authorization", "Bearer " + password);
    byte[] body =
        click ? (select(s) + " FORMAT JSON").getBytes(StandardCharsets.UTF_8) : new byte[0];
    var root = mapper.readTree(EnterpriseHttp.request(s.url(), headers, body, LIMIT));
    var data = root.isArray() ? root : root.path("data");
    if (!data.isArray() || data.isEmpty() || !data.get(0).isObject()) {
      throw invalid("请返回非空对象数组或 data 数组");
    }
    var rows = new ArrayList<List<String>>();
    var keys = List.copyOf(data.get(0).propertyNames());
    FileSources.append(rows, keys);
    for (var item : data) {
      if (!item.isObject() || item.size() != keys.size()) {
        throw invalid("各行字段必须一致");
      }
      var row = new ArrayList<String>();
      for (String key : keys) {
        var value = item.path(key);
        if (value.isMissingNode() || value.isContainer()) {
          throw invalid("请提供字段一致的平铺数据");
        }
        row.add(value.isNull() ? "" : value.asString());
      }
      FileSources.append(rows, row);
    }
    return FileSources.validated(rows);
  }

  private static String select(Source s) {
    String sql = s.query().strip();
    if (!sql.matches("(?is)select\\s+[^;]+")) {
      throw config("快照查询仅支持单条 SELECT");
    }
    return sql;
  }

  private FileSources.Sheet database(Source s) throws SQLException, IOException {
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
            try (var result = stmt.executeQuery(select(s))) {
              return readRows(result);
            }
          }
        });
  }

  static FileSources.Sheet readRows(java.sql.ResultSet result) throws SQLException {
    var meta = result.getMetaData();
    var rows = new ArrayList<List<String>>();
    var names = new ArrayList<String>();
    for (int i = 1; i <= meta.getColumnCount(); i++) {
      names.add(meta.getColumnLabel(i));
    }
    FileSources.append(rows, names);
    int bytes = 0;
    while (result.next()) {
      var row = new ArrayList<String>();
      for (int i = 1; i <= names.size(); i++) {
        var value = Objects.toString(result.getString(i), "");
        bytes += value.getBytes(StandardCharsets.UTF_8).length;
        if (bytes > LIMIT) {
          throw invalid("快照超过 5 MB，请缩小查询范围");
        }
        row.add(value);
      }
      FileSources.append(rows, row);
    }
    return FileSources.validated(rows);
  }

  private static PullException config(String message) {
    return new PullException(Reason.CONFIG, message);
  }

  private static BiException invalid(String message) {
    return new BiException(ErrorCode.INVALID_REQUEST, message);
  }
}
