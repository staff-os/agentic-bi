package io.staffos.datasource.jdbc;

import io.staffos.datasource.ConnectionSettings;
import io.staffos.datasource.DataSourceType;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import org.jspecify.annotations.Nullable;

/** 对应驱动的会话检查。测试连接和连接池必须使用同一策略。 */
enum SessionCheck {
    STANDARD,
    SQLSERVER {
        @Override
        void verify(Connection c, ConnectionSettings s) throws SQLException {
            String actual = c.getSchema();
            if (actual == null || !actual.equalsIgnoreCase(s.schema())) {
                throw new SQLException(message(s), "42501");
            }
        }

        @Override
        String initSql(ConnectionSettings s) {
            return "IF ISNULL(SCHEMA_NAME(), N'') <> N'"
                    + s.schema()
                    + "' RAISERROR(N'"
                    + message(s)
                    + "', 16, 1)";
        }

        // Schema 已经过名称校验，提示和初始化语句中均不拼接用户名。
        private String message(ConnectionSettings s) {
            return "账号的默认 Schema 不是 "
                    + s.schema()
                    + "。请让数据库管理员执行 ALTER USER <账号> WITH DEFAULT_SCHEMA = "
                    + s.schema()
                    + "，或在连接设置中改填账号的默认 Schema";
        }
    },
    ORACLE {
        @Override
        void verify(Connection c, ConnectionSettings s) throws SQLException {
            try (Statement st = c.createStatement()) {
                st.setQueryTimeout(5);
                st.execute(initSql(s));
            } catch (SQLException e) {
                if (e.getErrorCode() == ErrorClassifier.ORACLE_NO_SUCH_SCHEMA) {
                    throw new SQLException("Schema " + s.schema() + " 不存在", e.getSQLState(), e);
                }
                throw e;
            }
        }

        @Override
        String initSql(ConnectionSettings s) {
            // Schema 已通过名称校验，测试和池中新建连接均指定同一模式。
            return "ALTER SESSION SET CURRENT_SCHEMA = \"" + s.schema() + "\"";
        }
    },
    CLICKHOUSE {
        @Override
        void verify(Connection c, ConnectionSettings s) throws SQLException {
            // 驱动的存活检查只验证网络，还要确认数据库与只读设置可用。
            try (Statement st = c.createStatement()) {
                st.setQueryTimeout(5);
                st.executeQuery("SELECT currentDatabase()").close();
            }
        }
    };

    void verify(Connection c, ConnectionSettings s) throws SQLException {
        // 其他驱动沿用 ConnectionTester 的只读与存活检查。
    }

    @Nullable String initSql(ConnectionSettings s) {
        return null;
    }

    static @Nullable String initSql(DataSourceType type, ConnectionSettings s) {
        return JdbcAdapter.of(type).session().initSql(s);
    }
}
