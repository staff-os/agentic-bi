package io.staffos.app.config;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import io.micrometer.observation.ObservationRegistry;
import io.staffos.app.store.HolidayCalendars;
import io.staffos.app.store.SharedSemantics;
import io.staffos.datasource.DataSourceService;
import io.staffos.governance.limits.ResourceLimits;
import io.staffos.permission.PermissionDirectory;
import io.staffos.query.QueryLimits;
import io.staffos.query.QueryService;
import io.staffos.query.acl.ExportGuard;
import io.staffos.query.acl.PermissionEngine;
import io.staffos.query.compile.SemanticCompiler;
import io.staffos.query.demo.DemoModel;
import io.staffos.query.demo.DemoWarehouse;
import io.staffos.query.exec.JdbcQueryExecutor;
import io.staffos.query.exec.QueryExecutor;
import io.staffos.query.gateway.SqlGateway;
import io.staffos.query.result.ResultCache;
import io.staffos.query.result.ResultStore;
import io.staffos.query.time.TimeResolver;
import io.staffos.semantic.model.SemanticModel;
import io.staffos.semantic.service.SemanticModelLoader;
import io.staffos.semantic.service.SemanticRepository;
import java.io.IOException;
import java.io.InputStream;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import javax.sql.DataSource;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Semantic layer and query engine. Warehouse pools are deliberately not {@code DataSource} beans:
 * the application's own DataSource holds platform metadata, warehouses are reached only through the
 * query engine.
 */
@Configuration
public class CoreConfig {

    /** Warehouse connection pools, closed on shutdown. */
    public static final class WarehousePools implements AutoCloseable {
        private final Map<String, DataSource> pools;

        WarehousePools(Map<String, DataSource> pools) {
            this.pools = Map.copyOf(pools);
        }

        public Map<String, DataSource> pools() {
            return pools;
        }

        @Override
        public void close() {
            pools.values()
                    .forEach(p -> {
                        if (p instanceof HikariDataSource h) {
                            h.close();
                        }
                    });
        }
    }

    @Bean
    ZoneId businessZone(PlatformProperties props) {
        return ZoneId.of(props.timezone());
    }

    /** Demo anchors dates on a configured day; time still moves so tokens and logs stay real. */
    @Bean
    Clock clock(PlatformProperties props, ZoneId zone) {
        Clock system = Clock.system(zone);
        LocalDate anchor = props.demo() == null ? null : props.demo().anchor();
        if (anchor == null) {
            return system;
        }
        LocalDate today = LocalDate.now(system);
        return Clock.offset(system, Duration.ofDays(anchor.toEpochDay() - today.toEpochDay()));
    }

    @Bean
    TimeResolver timeResolver(
            Clock clock, ZoneId zone, PlatformProperties props, HolidayCalendars holidays) {
        return new TimeResolver(clock, zone, props.fiscalStartMonth(), holidays::of);
    }

    @Bean
    SharedSemantics semanticRepository(
            PlatformProperties props,
            Clock clock,
            JdbcClient jdbc,
            tools.jackson.databind.json.JsonMapper json)
            throws IOException {
        String sharedEditor = Objects.requireNonNullElse(props.sharedEditor(), "").strip();
        if (props.demo() != null && props.demo().enabled()) {
            return new SharedSemantics(
                    DemoModel.load(LocalDate.now(clock)), jdbc, json, sharedEditor);
        }
        List<InputStream> docs = new ArrayList<>();
        PathMatchingResourcePatternResolver resolver = new PathMatchingResourcePatternResolver();
        for (String location : props.semanticModels()) {
            for (Resource r : resolver.getResources(location)) {
                docs.add(r.getInputStream());
            }
        }
        try {
            SemanticModel model = new SemanticModelLoader().load(docs);
            return new SharedSemantics(model, jdbc, json, sharedEditor);
        } finally {
            for (InputStream in : docs) {
                in.close();
            }
        }
    }

    @Bean(destroyMethod = "close")
    WarehousePools warehousePools(PlatformProperties props, Clock clock) {
        Map<String, DataSource> pools = new LinkedHashMap<>();
        if (props.demo() != null && props.demo().enabled()) {
            HikariDataSource demo =
                    pool(
                            "warehouse",
                            new PlatformProperties.Warehouse(
                                    "jdbc:h2:mem:warehouse;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH;DB_CLOSE_DELAY=-1",
                                    "sa",
                                    "",
                                    8));
            DemoWarehouse.load(demo, LocalDate.now(clock));
            pools.put("warehouse", demo);
        }
        if (props.warehouses() != null) {
            props.warehouses().forEach((k, w) -> pools.put(k, pool(k, w)));
        }
        return new WarehousePools(pools);
    }

    private static HikariDataSource pool(String name, PlatformProperties.Warehouse w) {
        HikariConfig c = new HikariConfig();
        c.setPoolName("warehouse-" + name);
        c.setJdbcUrl(w.url());
        c.setUsername(w.username());
        c.setPassword(w.password());
        c.setMaximumPoolSize(w.maxPoolSize() <= 0 ? 8 : w.maxPoolSize());
        c.setReadOnly(true);
        return new HikariDataSource(c);
    }

    @Bean
    QueryExecutor queryExecutor(
            DataSourceService dataSources,
            ObservationRegistry observations,
            io.staffos.query.exec.QueryScheduler scheduler) {
        return new JdbcQueryExecutor(dataSources::pool, observations, scheduler);
    }

    @Bean
    PermissionEngine permissionEngine(PermissionDirectory permissions) {
        return new PermissionEngine(permissions);
    }

    @Bean
    ExportGuard exportGuard(PermissionDirectory permissions, SharedSemantics semantics) {
        return new ExportGuard(permissions, semantics);
    }

    @Bean
    QueryLimits queryLimits(ResourceLimits limits) {
        return new QueryLimits(
                limits.defaultRows(),
                limits.maxRows(),
                limits.previewRows(),
                limits.queryTimeout(),
                limits.maxQueryTimeout());
    }

    @Bean
    ResultStore resultStore(io.staffos.app.store.JdbcResultBackend backend) {
        return new ResultStore(2_000, backend);
    }

    @Bean
    SemanticCompiler semanticCompiler(
            PermissionEngine permissions, TimeResolver time, QueryPeriodProperties defaults) {
        return new SemanticCompiler(permissions, time, defaults.rules());
    }

    @Bean
    QueryService queryService(
            SemanticRepository semantics,
            SemanticCompiler compiler,
            QueryExecutor executor,
            ResultStore store,
            QueryLimits limits,
            Clock clock,
            ObservationRegistry observations,
            QueryService.Metadata metadata) {
        return new QueryService(
                semantics,
                compiler,
                executor,
                new ResultCache(clock, Duration.ofMinutes(10), 5_000),
                store,
                limits,
                observations,
                metadata);
    }

    @Bean
    SqlGateway sqlGateway(
            SemanticRepository semantics,
            PermissionEngine permissions,
            QueryExecutor executor,
            ResultStore store,
            QueryLimits limits) {
        return new SqlGateway(semantics, permissions, executor, store, limits);
    }
}
