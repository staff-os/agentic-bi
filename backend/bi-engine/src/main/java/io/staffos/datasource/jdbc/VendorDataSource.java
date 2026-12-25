package io.staffos.datasource.jdbc;

import io.staffos.datasource.ConnectionSettings;
import io.staffos.datasource.DataSourceType;
import java.sql.Connection;
import java.sql.SQLException;
import org.springframework.jdbc.datasource.AbstractDataSource;

/** Opens connections with a driver from {@link VendorDrivers}, always for the same account. */
final class VendorDataSource extends AbstractDataSource {
    private final VendorDrivers drivers;
    private final DataSourceType type;
    private final ConnectionSettings settings;
    private final String password;

    VendorDataSource(
            VendorDrivers drivers,
            DataSourceType type,
            ConnectionSettings settings,
            String password) {
        this.drivers = drivers;
        this.type = type;
        this.settings = settings;
        this.password = password;
    }

    @Override
    public Connection getConnection() throws SQLException {
        return drivers.connect(
                type, JdbcUrls.url(type, settings), JdbcUrls.properties(type, settings, password));
    }

    @Override
    public Connection getConnection(String username, String other) throws SQLException {
        throw new SQLException("A pool connects with the saved account only");
    }

    /** The timeout is one of the connection properties. */
    @Override
    public void setLoginTimeout(int seconds) {}
}
