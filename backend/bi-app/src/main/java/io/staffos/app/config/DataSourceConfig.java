package io.staffos.app.config;

import io.staffos.app.config.CoreConfig.WarehousePools;
import io.staffos.datasource.DataSourceService;
import io.staffos.datasource.DataSourceStore;
import io.staffos.datasource.DataSourceType;
import io.staffos.datasource.Usage;
import io.staffos.datasource.crypto.SecretCipher;
import io.staffos.datasource.jdbc.ConnectionPools;
import io.staffos.datasource.jdbc.ConnectionTester;
import io.staffos.datasource.jdbc.HostPolicy;
import io.staffos.datasource.jdbc.VendorDrivers;
import io.staffos.modeling.DatasetStore;
import io.staffos.semantic.model.SemanticModel;
import io.staffos.semantic.service.SemanticRepository;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.event.EventListener;
import org.springframework.core.annotation.Order;

/** Data sources: encrypted credentials, connection tests, pools, and the deployment's built-ins. */
@Configuration(proxyBeanMethods = false)
public class DataSourceConfig {
    private static final Logger LOG = LoggerFactory.getLogger(DataSourceConfig.class);
    private static final Map<String, String> DEMO_NAMES = Map.of("warehouse", "演示数仓");

    /** Drivers the deployment provides, for direct connections and external snapshots alike. */
    @Bean(destroyMethod = "close")
    VendorDrivers vendorDrivers(
            @Value("${bi.enterprise.drivers:integrations/drivers}") String directory) {
        return new VendorDrivers(Path.of(directory));
    }

    @Bean(destroyMethod = "close")
    DataSourceService dataSourceService(
            DataSourceStore store,
            DataSourceProperties props,
            SemanticRepository semantic,
            WarehousePools warehouses,
            io.staffos.app.store.FileSources files,
            DatasetStore datasets,
            VendorDrivers drivers,
            Clock clock) {
        var options =
                new DataSourceService.Options(
                        props.allowEmbedded(),
                        props.maxTables() > 0 ? props.maxTables() : 5_000,
                        props.previewRows() > 0 ? props.previewRows() : 50,
                        Duration.ofSeconds(15));
        Boolean blockLinkLocal = props.blockLinkLocal();
        Boolean blockLoopback = props.blockLoopback();
        List<String> blockedHosts = props.blockedHosts();
        HostPolicy hostPolicy =
                new HostPolicy(
                        blockedHosts == null ? List.of() : blockedHosts,
                        blockLinkLocal == null || blockLinkLocal,
                        blockLoopback == null || blockLoopback);
        var service =
                new DataSourceService(
                        store,
                        new SecretCipher(props.secretKey()),
                        new ConnectionTester(hostPolicy, clock, drivers),
                        new ConnectionPools(drivers, hostPolicy),
                        new DataSourceService.UsageLookup() {
                            @Override
                            public List<Usage> of(String key) {
                                return usages(semantic.current(), datasets, "*", key);
                            }

                            @Override
                            public List<Usage> of(String key, String tenant) {
                                return usages(semantic.forTenant(tenant), datasets, tenant, key);
                            }
                        },
                        options,
                        clock);
        service.filePool(files::pool);
        SemanticModel model = semantic.current();
        warehouses
                .pools()
                .forEach((key, pool) ->
                        service.registerBuiltIn(
                                new DataSourceService.BuiltIn(
                                        key,
                                        DEMO_NAMES.getOrDefault(key, key),
                                        description(model, key),
                                        typeOf(pool),
                                        pool)));
        return service;
    }

    /** Built-in sources are tested and synced once the application is up, so lists show tables. */
    @EventListener(ApplicationReadyEvent.class)
    @Order(0)
    void syncBuiltIns(ApplicationReadyEvent event) {
        DataSourceService service = event.getApplicationContext().getBean(DataSourceService.class);
        for (var r : service.list("*")) {
            if (!r.builtIn()) {
                continue;
            }
            try {
                if (service.test("*", r.key()).ok()) {
                    service.sync("*", r.key());
                }
            } catch (RuntimeException e) {
                LOG.warn(
                        "Built-in data source {} could not be synced: {}", r.key(), e.getMessage());
            }
        }
    }

    /** Published datasets in the model and the tenant's drafts that read from a source. */
    static List<Usage> usages(
            SemanticModel model, DatasetStore datasets, String tenant, String key) {
        Map<String, Usage> out = new LinkedHashMap<>();
        model.datasets().stream()
                .filter(d -> key.equals(d.dataSource()))
                .forEach(d -> out.put(d.key(), new Usage("dataset", d.key(), d.name())));
        datasets.list(tenant).stream()
                .filter(d -> key.equals(d.draft().dataSource()))
                .forEach(d ->
                        out.putIfAbsent(d.key(), new Usage("dataset", d.key(), d.draft().name())));
        return List.copyOf(out.values());
    }

    private static String description(SemanticModel model, String key) {
        return model.dataSources().stream()
                .filter(d -> d.key().equals(key) && d.description() != null)
                .map(io.staffos.semantic.model.DataSource::description)
                .findFirst()
                .orElse("由部署配置提供的数据源");
    }

    private static DataSourceType typeOf(javax.sql.DataSource pool) {
        String url =
                pool instanceof com.zaxxer.hikari.HikariDataSource h && h.getJdbcUrl() != null
                        ? h.getJdbcUrl().toLowerCase(Locale.ROOT)
                        : "";
        if (url.startsWith("jdbc:mysql:")) {
            return DataSourceType.MYSQL;
        }
        if (url.startsWith("jdbc:postgresql:")) {
            return DataSourceType.POSTGRESQL;
        }
        return DataSourceType.H2;
    }
}
