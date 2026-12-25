package io.staffos.datasource.jdbc;

import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.datasource.ConnectionSettings;
import io.staffos.datasource.DataSourceType;
import java.util.function.Function;

/** 按驱动协议组合地址、会话和目录策略。SQL 方言由建模层独立选择。 */
record JdbcAdapter(
        Function<ConnectionSettings, String> address,
        SessionCheck session,
        JdbcCatalog catalog,
        JdbcUrls.Options options) {
    private JdbcAdapter(
            Function<ConnectionSettings, String> address,
            SessionCheck session,
            JdbcCatalog catalog) {
        this(address, session, catalog, JdbcUrls.Options.STANDARD);
    }

    private static final JdbcAdapter ORACLE =
            new JdbcAdapter(
                    s -> "jdbc:oracle:thin:@//" + s.host() + ":" + s.port() + "/" + s.database(),
                    SessionCheck.ORACLE,
                    SystemCatalog.ORACLE,
                    JdbcUrls.Options.ORACLE);

    private static final JdbcAdapter MYSQL =
            new JdbcAdapter(JdbcUrls::mysql, SessionCheck.STANDARD, DriverCatalog.DATABASE);
    private static final JdbcAdapter POSTGRESQL =
            new JdbcAdapter(JdbcUrls::postgres, SessionCheck.STANDARD, DriverCatalog.SCHEMA);
    private static final JdbcAdapter SQLSERVER =
            new JdbcAdapter(JdbcUrls::sqlServer, SessionCheck.SQLSERVER, SystemCatalog.SQLSERVER);
    private static final JdbcAdapter CLICKHOUSE =
            new JdbcAdapter(
                    JdbcUrls::clickHouse, SessionCheck.CLICKHOUSE, SystemCatalog.CLICKHOUSE);
    private static final JdbcAdapter H2 =
            new JdbcAdapter(
                    s -> "jdbc:h2:mem:" + s.database() + ";IFEXISTS=TRUE",
                    SessionCheck.STANDARD,
                    DriverCatalog.SCHEMA);

    String url(ConnectionSettings settings) {
        return address.apply(settings);
    }

    static JdbcAdapter of(DataSourceType type) {
        return switch (type.protocol()) {
            case MYSQL -> MYSQL;
            case POSTGRESQL -> POSTGRESQL;
            case SQLSERVER -> SQLSERVER;
            case ORACLE -> ORACLE;
            case CLICKHOUSE -> CLICKHOUSE;
            case H2 -> H2;
            // 文件源只允许在平台提供的连接上读元数据，不能通过设置创建直连。
            case NONE ->
                    new JdbcAdapter(
                            s -> {
                                throw new BiException(
                                        ErrorCode.INVALID_REQUEST, type.label() + " 暂不支持，敬请期待");
                            },
                            SessionCheck.STANDARD,
                            DriverCatalog.SCHEMA);
        };
    }
}
