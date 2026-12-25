package io.staffos.app.store;

import io.staffos.app.config.EnterpriseProperties.Source;
import io.staffos.datasource.jdbc.VendorDrivers;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.Properties;
import org.springframework.stereotype.Component;

/** 用部署方提供的驱动读取外部快照。直连使用同一批驱动，见 {@link VendorDrivers}。 */
@Component
public class SnapshotDrivers {
    private final VendorDrivers drivers;

    public SnapshotDrivers(VendorDrivers drivers) {
        this.drivers = drivers;
    }

    @FunctionalInterface
    interface Work<T> {
        T run(Connection connection) throws SQLException;
    }

    <T> T read(Source s, Work<T> work) throws SQLException {
        var props = new Properties();
        if (s.username() != null) {
            props.setProperty("user", s.username());
        }
        if (s.password() != null) {
            props.setProperty("password", s.password());
        }
        try (var conn = drivers.connect(s.type(), s.url(), props)) {
            return work.run(conn);
        }
    }
}
