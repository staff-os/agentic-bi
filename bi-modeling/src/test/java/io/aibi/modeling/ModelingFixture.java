package io.aibi.modeling;

import io.aibi.common.Scope;
import io.aibi.datasource.DataSourceService;
import io.aibi.datasource.DataSourceType;
import io.aibi.datasource.crypto.SecretCipher;
import io.aibi.datasource.jdbc.ConnectionPools;
import io.aibi.datasource.jdbc.ConnectionTester;
import io.aibi.datasource.jdbc.HostPolicy;
import io.aibi.query.QueryLimits;
import io.aibi.query.QueryService;
import io.aibi.query.acl.PermissionEngine;
import io.aibi.query.compile.SemanticCompiler;
import io.aibi.query.demo.DemoModel;
import io.aibi.query.demo.DemoWarehouse;
import io.aibi.query.exec.JdbcQueryExecutor;
import io.aibi.query.result.ResultCache;
import io.aibi.query.result.ResultStore;
import io.aibi.query.time.TimeResolver;
import io.aibi.semantic.service.InMemorySemanticRepository;
import io.micrometer.observation.ObservationRegistry;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.h2.jdbcx.JdbcDataSource;

/** The demo warehouse as a built-in data source, the YAML demo model and a modeling service. */
final class ModelingFixture implements AutoCloseable {
  static final LocalDate ANCHOR = LocalDate.of(2026, 12, 15);
  static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
  static final String TENANT = "acme";
  static final Scope SAM =
      new Scope(TENANT, "w", "sam", Set.of(Scope.DATA_STEWARD), Map.of("area", List.of("华东")), 2);
  static final Scope ADMIN = new Scope(TENANT, "w", "root", Set.of(Scope.ADMIN), Map.of(), 3);

  final Clock clock = Clock.fixed(ANCHOR.atTime(10, 0).toInstant(ZoneOffset.ofHours(8)), ZONE);
  final JdbcDataSource h2 = new JdbcDataSource();
  final MemoryDataSourceStore dataSourceStore = new MemoryDataSourceStore();
  final DataSourceService dataSources;
  final MemoryDatasetStore store;
  InMemorySemanticRepository semantics;
  QueryService queries;
  ModelingService service;

  ModelingFixture() {
    this(new MemoryDatasetStore());
  }

  ModelingFixture(MemoryDatasetStore store) {
    this.store = store;
    h2.setURL(
        "jdbc:h2:mem:mdl"
            + System.identityHashCode(this)
            + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH;DB_CLOSE_DELAY=-1");
    DemoWarehouse.load(h2, ANCHOR);
    dataSources =
        new DataSourceService(
            dataSourceStore,
            new SecretCipher(Base64.getEncoder().encodeToString(new byte[32])),
            new ConnectionTester(new HostPolicy(List.of(), true), clock),
            new ConnectionPools(),
            key -> List.of(),
            new DataSourceService.Options(true, 100, 50, Duration.ofSeconds(5)),
            clock);
    dataSources.registerBuiltIn(
        new DataSourceService.BuiltIn("warehouse", "演示数仓", "", DataSourceType.H2, h2));
    dataSources.test("*", "warehouse");
    dataSources.sync("*", "warehouse");
    restart();
  }

  /** A fresh semantic layer from YAML and a new service over the same stores. */
  void restart() {
    semantics = new InMemorySemanticRepository(DemoModel.load(ANCHOR));
    queries =
        new QueryService(
            semantics,
            new SemanticCompiler(new PermissionEngine(), new TimeResolver(clock, ZONE, 1)),
            new JdbcQueryExecutor(dataSources::pool),
            new ResultCache(clock, Duration.ofMinutes(10), 100),
            new ResultStore(100),
            QueryLimits.DEFAULTS,
            ObservationRegistry.NOOP);
    service = new ModelingService(store, dataSources, semantics, queries, clock);
  }

  @Override
  public void close() {
    dataSources.close();
  }
}
