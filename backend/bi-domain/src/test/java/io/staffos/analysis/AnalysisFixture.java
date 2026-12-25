package io.staffos.analysis;

import io.micrometer.observation.ObservationRegistry;
import io.staffos.analysis.AnalysisLayout.LayoutTime;
import io.staffos.common.Scope;
import io.staffos.query.QueryLimits;
import io.staffos.query.QueryService;
import io.staffos.query.acl.DatasetPolicies;
import io.staffos.query.acl.PermissionEngine;
import io.staffos.query.compile.SemanticCompiler;
import io.staffos.query.demo.DemoModel;
import io.staffos.query.demo.DemoWarehouse;
import io.staffos.query.exec.JdbcQueryExecutor;
import io.staffos.query.protocol.TimeSpec.TimeRange;
import io.staffos.query.result.ResultCache;
import io.staffos.query.result.ResultStore;
import io.staffos.query.time.TimeResolver;
import io.staffos.semantic.service.InMemorySemanticRepository;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.h2.jdbcx.JdbcDataSource;

/** Analyses over the demo model and warehouse, anchored on 2026-12-15. */
final class AnalysisFixture {
    static final LocalDate ANCHOR = LocalDate.of(2026, 12, 15);
    static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");

    static final Scope ALICE = scope("alice", "analyst", List.of("华东"));
    static final Scope BOB = scope("bob", "analyst", List.of("华南"));
    static final Scope SAM = scope("sam", Scope.DATA_STEWARD, List.of("华东", "华南", "华北"));
    static final Scope ADA = scope("ada", Scope.ADMIN, List.of());
    static final Scope GUEST = scope("guest", "viewer", List.of("华东"));

    /** A clock that moves one second each time it is read. */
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

    final InMemorySemanticRepository semantics =
            new InMemorySemanticRepository(DemoModel.load(ANCHOR));
    final MemoryAnalysisStore store = new MemoryAnalysisStore();
    final AnalysisService service;

    AnalysisFixture() {
        Clock queryClock = Clock.fixed(ANCHOR.atTime(10, 0).toInstant(ZoneOffset.ofHours(8)), ZONE);
        JdbcDataSource ds = new JdbcDataSource();
        ds.setURL(
                "jdbc:h2:mem:analysis"
                        + System.identityHashCode(this)
                        + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH;DB_CLOSE_DELAY=-1");
        DemoWarehouse.load(ds, ANCHOR);
        QueryService queries =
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
        service = new AnalysisService(semantics, queries, store, new TickingClock());
    }

    static Scope scope(String user, String role, List<String> areas) {
        return new Scope(
                "default",
                "default",
                user,
                Set.of(role),
                areas.isEmpty() ? Map.of() : Map.of("area", areas),
                "alice".equals(user) ? 2 : 3);
    }

    static LayoutTime lastWeek() {
        return new LayoutTime(null, TimeRange.relative("last_week", null), null);
    }

    /** GMV split by the given dimensions over last week. */
    static AnalysisLayout gmvBy(String... rows) {
        return new AnalysisLayout(
                null,
                List.of("gmv"),
                List.of(rows),
                null,
                lastWeek(),
                List.of(),
                List.of(),
                null,
                100,
                false,
                "auto",
                java.util.List.of());
    }
}
