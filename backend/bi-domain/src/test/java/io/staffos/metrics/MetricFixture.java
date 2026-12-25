package io.staffos.metrics;

import io.micrometer.observation.ObservationRegistry;
import io.staffos.common.Scope;
import io.staffos.query.QueryLimits;
import io.staffos.query.QueryService;
import io.staffos.query.acl.DatasetPolicies;
import io.staffos.query.acl.PermissionEngine;
import io.staffos.query.compile.SemanticCompiler;
import io.staffos.query.demo.DemoModel;
import io.staffos.query.demo.DemoWarehouse;
import io.staffos.query.exec.JdbcQueryExecutor;
import io.staffos.query.result.ResultCache;
import io.staffos.query.result.ResultStore;
import io.staffos.query.time.TimeResolver;
import io.staffos.semantic.service.DependentAssetProvider;
import io.staffos.semantic.service.DependentAssetProvider.AssetUse;
import io.staffos.semantic.service.InMemorySemanticRepository;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.h2.jdbcx.JdbcDataSource;

/** Metric management over the demo model and warehouse, anchored on 2026-12-15. */
final class MetricFixture {
    static final LocalDate ANCHOR = LocalDate.of(2026, 12, 15);
    static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");

    /** A clock that moves one second each time it is read, so updates get distinct times. */
    static final class TickingClock extends Clock {
        private Instant now = ANCHOR.atTime(10, 0).toInstant(ZoneOffset.ofHours(8));

        @Override
        public ZoneId getZone() {
            return ZONE;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public synchronized Instant instant() {
            now = now.plusSeconds(1);
            return now;
        }
    }

    static final Scope SAM = scope("sam", Scope.DATA_STEWARD);
    static final Scope ADA = scope("ada", Scope.ADMIN);
    static final Scope ALICE = scope("alice", "analyst");

    final InMemorySemanticRepository semantics =
            new InMemorySemanticRepository(DemoModel.load(ANCHOR));
    final MemoryChangeStore store = new MemoryChangeStore();
    final List<MetricNotifier.Recipient> told = new ArrayList<>();
    final List<MetricNotifier.Notice> notices = new ArrayList<>();
    final List<AssetUse> uses = new ArrayList<>();
    final QueryService queries;
    final MetricService service;

    MetricFixture() {
        Clock queryClock = Clock.fixed(ANCHOR.atTime(10, 0).toInstant(ZoneOffset.ofHours(8)), ZONE);
        JdbcDataSource ds = new JdbcDataSource();
        ds.setURL(
                "jdbc:h2:mem:metrics"
                        + System.identityHashCode(this)
                        + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH;DB_CLOSE_DELAY=-1");
        DemoWarehouse.load(ds, ANCHOR);
        queries =
                new QueryService(
                        semantics,
                        new SemanticCompiler(
                                new PermissionEngine(DatasetPolicies.NONE),
                                new TimeResolver(queryClock, ZONE, 1)),
                        new JdbcQueryExecutor(Map.of("warehouse", ds)),
                        new ResultCache(queryClock, Duration.ofMinutes(10), 100),
                        new ResultStore(100),
                        QueryLimits.DEFAULTS,
                        ObservationRegistry.NOOP);
        MetricNotifier notifier =
                (recipients, notice) -> {
                    told.addAll(recipients);
                    notices.add(notice);
                };
        DependentAssetProvider provider =
                new DependentAssetProvider() {
                    @Override
                    public List<String> assetsUsing(String metricKey, String tenant) {
                        return List.of();
                    }

                    @Override
                    public List<AssetUse> usesOf(String metricKey) {
                        return uses.stream().filter(u -> u.title().contains(metricKey)).toList();
                    }
                };
        service =
                new MetricService(
                        semantics, queries, store, notifier, List.of(provider), new TickingClock());
    }

    /** A fresh service over the same store and a freshly loaded model, as after a restart. */
    MetricService restarted(InMemorySemanticRepository fresh) {
        return new MetricService(
                fresh, queries, store, (r, n) -> {}, List.of(), new TickingClock());
    }

    static Scope scope(String user, String role) {
        return new Scope(
                "default",
                "default",
                user,
                Set.of(role),
                Map.of("area", "alice".equals(user) ? List.of("华东") : List.of("华东", "华南", "华北")),
                "alice".equals(user) ? 2 : 3);
    }
}
