package io.aibi.permission;

import io.aibi.common.Scope;
import io.aibi.common.directory.UserProfile;
import io.aibi.datasource.DataSourceService;
import io.aibi.datasource.DataSourceType;
import io.aibi.datasource.crypto.SecretCipher;
import io.aibi.datasource.jdbc.ConnectionPools;
import io.aibi.datasource.jdbc.ConnectionTester;
import io.aibi.datasource.jdbc.HostPolicy;
import io.aibi.modeling.ModelingService;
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
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.h2.jdbcx.JdbcDataSource;

/** The demo warehouse and model, four users in the directory and the permission services. */
final class PermissionFixture implements AutoCloseable {
  static final LocalDate ANCHOR = LocalDate.of(2026, 12, 15);
  static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
  static final String TENANT = "t1";
  static final Scope ALICE =
      new Scope(TENANT, "w1", "alice", Set.of("analyst"), Map.of("area", List.of("华东")), 1);
  static final Scope BOB =
      new Scope(TENANT, "w1", "bob", Set.of("analyst"), Map.of("area", List.of("华南")), 1);
  static final Scope SAM =
      new Scope(
          TENANT,
          "w1",
          "sam",
          Set.of("analyst", "data_steward"),
          Map.of("area", List.of("华东", "华南", "华北")),
          2);
  static final Scope ROOT = new Scope(TENANT, "w1", "root", Set.of(Scope.ADMIN), Map.of(), 3);

  /** A clock tests can move. */
  static final class MutableClock extends Clock {
    Instant now;

    MutableClock(Instant now) {
      this.now = now;
    }

    @Override
    public ZoneId getZone() {
      return ZONE;
    }

    @Override
    public Clock withZone(ZoneId zone) {
      return this;
    }

    @Override
    public Instant instant() {
      return now;
    }
  }

  final MutableClock clock =
      new MutableClock(ANCHOR.atTime(10, 0).toInstant(ZoneOffset.ofHours(8)));
  final JdbcDataSource h2 = new JdbcDataSource();
  final DataSourceService dataSources;
  final MemoryPermissionStore store = new MemoryPermissionStore();
  final MemoryDirectory users = new MemoryDirectory();
  final PermissionDirectory directory;
  final PermissionEngine engine;
  final InMemorySemanticRepository semantics;
  final QueryService queries;
  final ModelingService modeling;
  final PermissionService service;
  final PermissionPreview preview;

  PermissionFixture() {
    h2.setURL(
        "jdbc:h2:mem:perm"
            + System.identityHashCode(this)
            + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH;DB_CLOSE_DELAY=-1");
    DemoWarehouse.load(h2, ANCHOR);
    dataSources =
        new DataSourceService(
            new MemoryDataSourceStore(),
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
    directory = new PermissionDirectory(store, clock, Duration.ofSeconds(5));
    engine = new PermissionEngine(directory);
    semantics = new InMemorySemanticRepository(DemoModel.load(ANCHOR));
    queries =
        new QueryService(
            semantics,
            new SemanticCompiler(engine, new TimeResolver(clock, ZONE, 1)),
            new JdbcQueryExecutor(dataSources::pool),
            new ResultCache(clock, Duration.ofMinutes(10), 100),
            new ResultStore(100),
            QueryLimits.DEFAULTS,
            ObservationRegistry.NOOP);
    modeling =
        new ModelingService(
            new MemoryDatasetStore(), dataSources, semantics, queries, engine, clock);
    service = new PermissionService(store, directory, semantics, users, clock);
    preview = new PermissionPreview(service, directory, engine, semantics, queries, modeling);
    for (Scope s : List.of(ALICE, BOB, SAM, ROOT)) {
      users.record(new UserProfile(s, s.userId() + " 名", null, clock.instant()));
    }
  }

  @Override
  public void close() {
    dataSources.close();
  }
}
