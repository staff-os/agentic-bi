package io.staffos.query.compile;

import io.staffos.dialect.DialectId;
import io.staffos.semantic.model.Dataset.DatasetField;
import io.staffos.semantic.model.Enums.AggFunction;

/** 保留既有编译入口及已编译查询中的枚举值。 */
public enum Dialect {
  H2(new QueryDialect.H2()),
  POSTGRES(new QueryDialect("DOUBLE PRECISION")),
  STARROCKS(new QueryDialect("DOUBLE")),
  MYSQL(new QueryDialect.MySql()),
  SQLSERVER(new QueryDialect.SqlServer()),
  CLICKHOUSE(new QueryDialect.ClickHouse());

  private final QueryDialect renderer;

  Dialect(QueryDialect renderer) {
    this.renderer = renderer;
  }

  public static Dialect of(String name) {
    return switch (DialectId.fromName(name)) {
      case H2 -> H2;
      case POSTGRES -> POSTGRES;
      case STARROCKS -> STARROCKS;
      case MYSQL -> MYSQL;
      case SQLSERVER -> SQLSERVER;
      case CLICKHOUSE -> CLICKHOUSE;
    };
  }

  public String doubleType() {
    return renderer.doubleType();
  }

  public String bucket(String expr, String grain) {
    return renderer.bucket(expr, grain);
  }

  public String day(String expr) {
    return renderer.day(expr);
  }

  String dateParam() {
    return renderer.dateParam();
  }

  String nullText() {
    return renderer.nullText();
  }

  String nullDate() {
    return renderer.nullDate();
  }

  boolean ordersByExpression() {
    return renderer.ordersByExpression();
  }

  String page(String order, int limit) {
    return renderer.page(order, limit);
  }

  String aggregate(AggFunction fn) {
    return renderer.aggregate(fn);
  }

  String widen(AggFunction fn, DatasetField field) {
    return renderer.widen(fn, field);
  }
}
