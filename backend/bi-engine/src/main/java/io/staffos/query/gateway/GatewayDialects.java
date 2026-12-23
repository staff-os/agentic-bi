package io.staffos.query.gateway;

import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import java.util.Locale;
import org.apache.calcite.sql.SqlDialect;
import org.apache.calcite.sql.SqlLiteral;
import org.apache.calcite.sql.SqlNode;
import org.apache.calcite.sql.SqlNodeList;
import org.apache.calcite.sql.SqlOrderBy;
import org.apache.calcite.sql.SqlWriter;
import org.apache.calcite.sql.dialect.ClickHouseSqlDialect;
import org.apache.calcite.sql.dialect.H2SqlDialect;
import org.apache.calcite.sql.dialect.MssqlSqlDialect;
import org.apache.calcite.sql.dialect.MysqlSqlDialect;
import org.apache.calcite.sql.dialect.OracleSqlDialect;
import org.apache.calcite.sql.dialect.PostgresqlSqlDialect;
import org.apache.calcite.sql.dialect.StarRocksSqlDialect;
import org.checkerframework.checker.nullness.qual.Nullable;

/**
 * How the gateway writes checked SQL for each database. Calcite reads a backslash in a text as a
 * plain character, while the MySQL family and ClickHouse read it as an escape: unless it is
 * doubled, a text ending in one swallows its closing quote and what follows becomes SQL nobody
 * checked.
 */
final class GatewayDialects {
  private static final SqlDialect MYSQL =
      new MysqlSqlDialect(MysqlSqlDialect.DEFAULT_CONTEXT) {
        @Override
        public void quoteStringLiteral(StringBuilder buf, @Nullable String charset, String val) {
          escaped(buf, val);
        }
      };

  private static final SqlDialect STARROCKS =
      new StarRocksSqlDialect(StarRocksSqlDialect.DEFAULT_CONTEXT) {
        @Override
        public void quoteStringLiteral(StringBuilder buf, @Nullable String charset, String val) {
          escaped(buf, val);
        }
      };

  private static final SqlDialect CLICKHOUSE =
      new ClickHouseSqlDialect(ClickHouseSqlDialect.DEFAULT_CONTEXT) {
        @Override
        public void quoteStringLiteral(StringBuilder buf, @Nullable String charset, String val) {
          escaped(buf, val);
        }
      };

  private static final SqlDialect SQLSERVER =
      new MssqlSqlDialect(MssqlSqlDialect.DEFAULT_CONTEXT) {
        @Override
        public void quoteStringLiteral(StringBuilder buf, @Nullable String charset, String val) {
          // Without N the text is converted to the database's code page and Chinese may be lost.
          buf.append("N'").append(val.replace("'", "''")).append('\'');
        }

        @Override
        public void unparseOffsetFetch(
            SqlWriter writer, @Nullable SqlNode offset, @Nullable SqlNode fetch) {
          // Calcite leaves the limit out here, which would return every row.
          SqlNode from =
              offset == null
                  ? SqlLiteral.createExactNumeric(
                      "0", org.apache.calcite.sql.parser.SqlParserPos.ZERO)
                  : offset;
          unparseFetchUsingAnsi(writer, from, fetch);
        }
      };

  private static final SqlDialect ORACLE =
      new OracleSqlDialect(OracleSqlDialect.DEFAULT_CONTEXT) {
        @Override
        public void quoteStringLiteral(StringBuilder buf, @Nullable String charset, String val) {
          // Calcite writes Chinese as U&'...', which Oracle does not read.
          buf.append('\'').append(val.replace("'", "''")).append('\'');
        }

        @Override
        public StringBuilder quoteIdentifier(StringBuilder buf, String val) {
          // Between quotes only the exact name is found, and names are kept in upper case.
          return super.quoteIdentifier(buf, val.toUpperCase(Locale.ROOT));
        }
      };

  private GatewayDialects() {}

  /** The dialect of a data source's semantic dialect name. */
  static SqlDialect of(String name) {
    return switch (name.toLowerCase(Locale.ROOT)) {
      case "postgres", "postgresql" -> PostgresqlSqlDialect.DEFAULT;
      case "starrocks", "doris" -> STARROCKS;
      case "mysql" -> MYSQL;
      case "sqlserver" -> SQLSERVER;
      case "oracle" -> ORACLE;
      case "clickhouse" -> CLICKHOUSE;
      default -> H2SqlDialect.DEFAULT;
    };
  }

  /** The checked query as SQL of the data source. */
  static String write(SqlNode root, String name) {
    SqlDialect dialect = of(name);
    if (dialect == SQLSERVER
        && root instanceof SqlOrderBy o
        && o.orderList.equals(SqlNodeList.EMPTY)) {
      throw new BiException(
          ErrorCode.UNSAFE_SQL, "SQL Server needs ORDER BY together with LIMIT or FETCH");
    }
    return root.toSqlString(dialect).getSql();
  }

  private static void escaped(StringBuilder buf, String val) {
    buf.append('\'').append(val.replace("\\", "\\\\").replace("'", "''")).append('\'');
  }
}
