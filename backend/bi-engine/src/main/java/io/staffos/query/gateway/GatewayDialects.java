package io.staffos.query.gateway;

import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.dialect.DialectId;
import io.staffos.dialect.SqlText;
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
                public void quoteStringLiteral(
                        StringBuilder buf, @Nullable String charset, String val) {
                    buf.append(SqlText.BACKSLASH.quote(val));
                }
            };

    private static final SqlDialect STARROCKS =
            new StarRocksSqlDialect(StarRocksSqlDialect.DEFAULT_CONTEXT) {
                @Override
                public void quoteStringLiteral(
                        StringBuilder buf, @Nullable String charset, String val) {
                    buf.append(SqlText.BACKSLASH.quote(val));
                }
            };

    private static final SqlDialect CLICKHOUSE =
            new ClickHouseSqlDialect(ClickHouseSqlDialect.DEFAULT_CONTEXT) {
                @Override
                public void quoteStringLiteral(
                        StringBuilder buf, @Nullable String charset, String val) {
                    buf.append(SqlText.BACKSLASH.quote(val));
                }
            };

    private static final SqlDialect SQLSERVER =
            new MssqlSqlDialect(MssqlSqlDialect.DEFAULT_CONTEXT) {
                @Override
                public void quoteStringLiteral(
                        StringBuilder buf, @Nullable String charset, String val) {
                    // Without N the text is converted to the database's code page and Chinese may
                    // be lost.
                    buf.append(SqlText.UNICODE.quote(val));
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
                public void quoteStringLiteral(
                        StringBuilder buf, @Nullable String charset, String val) {
                    // Calcite writes Chinese as U&'...', which Oracle does not read.
                    buf.append(SqlText.STANDARD.quote(val));
                }

                @Override
                public StringBuilder quoteIdentifier(StringBuilder buf, String val) {
                    // Between quotes only the exact name is found, and names are kept in upper
                    // case.
                    return super.quoteIdentifier(buf, val.toUpperCase(Locale.ROOT));
                }
            };

    private GatewayDialects() {}

    private static final GatewayWriter SQL_SERVER_WRITER =
            new GatewayWriter(SQLSERVER) {
                @Override
                void validate(SqlNode root) {
                    if (root instanceof SqlOrderBy o && o.orderList.equals(SqlNodeList.EMPTY)) {
                        throw new BiException(
                                ErrorCode.UNSAFE_SQL,
                                "SQL Server needs ORDER BY together with LIMIT or FETCH");
                    }
                }
            };

    static GatewayWriter of(String name) {
        return switch (DialectId.fromName(name)) {
            case SQLSERVER -> SQL_SERVER_WRITER;
            case H2 -> H2_WRITER;
            case POSTGRES -> POSTGRES_WRITER;
            case MYSQL -> MYSQL_WRITER;
            case ORACLE -> ORACLE_WRITER;
            case CLICKHOUSE -> CLICKHOUSE_WRITER;
            case STARROCKS -> STARROCKS_WRITER;
        };
    }

    private static final GatewayWriter H2_WRITER = new GatewayWriter(H2SqlDialect.DEFAULT);
    private static final GatewayWriter POSTGRES_WRITER =
            new GatewayWriter(PostgresqlSqlDialect.DEFAULT);
    private static final GatewayWriter MYSQL_WRITER = new GatewayWriter(MYSQL);
    private static final GatewayWriter ORACLE_WRITER = new GatewayWriter(ORACLE);
    private static final GatewayWriter CLICKHOUSE_WRITER = new GatewayWriter(CLICKHOUSE);
    private static final GatewayWriter STARROCKS_WRITER = new GatewayWriter(STARROCKS);

    static String write(SqlNode root, String name) {
        return of(name).write(root);
    }

    static class GatewayWriter {
        private final SqlDialect dialect;

        GatewayWriter(SqlDialect dialect) {
            this.dialect = dialect;
        }

        void validate(SqlNode root) {
            // 默认沿用网关的通用校验。
        }

        final String write(SqlNode root) {
            validate(root);
            return root.toSqlString(dialect).getSql();
        }
    }
}
