package io.staffos.dashboard;

import io.micrometer.observation.ObservationRegistry;
import io.staffos.common.Scope;
import io.staffos.dashboard.DashboardSpec.Layout;
import io.staffos.dashboard.DashboardSpec.Widget;
import io.staffos.query.QueryLimits;
import io.staffos.query.QueryService;
import io.staffos.query.acl.DatasetPolicies;
import io.staffos.query.acl.ExportGuard;
import io.staffos.query.acl.PermissionEngine;
import io.staffos.query.compile.SemanticCompiler;
import io.staffos.query.demo.DemoModel;
import io.staffos.query.demo.DemoWarehouse;
import io.staffos.query.exec.JdbcQueryExecutor;
import io.staffos.query.protocol.SemanticQuery;
import io.staffos.query.result.ResultCache;
import io.staffos.query.result.ResultStore;
import io.staffos.query.time.TimeResolver;
import io.staffos.semantic.model.SemanticModel;
import io.staffos.semantic.service.InMemorySemanticRepository;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.UnaryOperator;
import org.h2.jdbcx.JdbcDataSource;

/** The demo model over the demo warehouse, and a dashboard service. */
final class DashboardFixture {
    static final LocalDate ANCHOR = LocalDate.of(2026, 12, 15);
    static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    static final String TENANT = "acme";
    static final Scope ALICE =
            new Scope(TENANT, "w", "alice", Set.of("analyst"), Map.of("area", List.of("华东")), 1);
    static final Scope BOB =
            new Scope(TENANT, "w", "bob", Set.of("analyst"), Map.of("area", List.of("华南")), 1);
    static final Scope GUEST =
            new Scope(TENANT, "w", "guest", Set.of("viewer"), Map.of("area", List.of("华东")), 0);
    static final Scope ADMIN = new Scope(TENANT, "w", "root", Set.of(Scope.ADMIN), Map.of(), 3);
    static final Scope OTHER_TENANT =
            new Scope("other", "w", "eve", Set.of("analyst"), Map.of("area", List.of("华东")), 1);
    static final Scope SUPPLY =
            new Scope(
                    TENANT,
                    "w",
                    "sam",
                    Set.of("analyst", Scope.DATA_STEWARD, "supply_analyst"),
                    Map.of("area", List.of("华东", "华南", "华北")),
                    2);

    final Clock clock = Clock.fixed(ANCHOR.atTime(10, 0).toInstant(ZoneOffset.ofHours(8)), ZONE);
    final MemoryDashboardStore store = new MemoryDashboardStore();
    final InMemorySemanticRepository semantics;
    final QueryService queries;
    final JdbcDataSource h2 = new JdbcDataSource();
    final DashboardService service;

    DashboardFixture() {
        this(DatasetPolicies.NONE, UnaryOperator.identity());
    }

    /** With dataset policies and an adjusted demo model. */
    DashboardFixture(DatasetPolicies policies, UnaryOperator<SemanticModel> model) {
        semantics = new InMemorySemanticRepository(model.apply(DemoModel.load(ANCHOR)));
        h2.setURL(
                "jdbc:h2:mem:dash"
                        + System.identityHashCode(this)
                        + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH;DB_CLOSE_DELAY=-1");
        DemoWarehouse.load(h2, ANCHOR);
        queries =
                new QueryService(
                        semantics,
                        new SemanticCompiler(
                                new PermissionEngine(policies), new TimeResolver(clock, ZONE, 1)),
                        new JdbcQueryExecutor(Map.of("warehouse", h2)),
                        new ResultCache(clock, Duration.ofMinutes(10), 100),
                        new ResultStore(100),
                        QueryLimits.DEFAULTS,
                        ObservationRegistry.NOOP);
        service =
                new DashboardService(
                        store,
                        semantics,
                        queries,
                        new ExportGuard(DatasetPolicies.NONE, semantics),
                        clock);
    }

    SemanticQuery query(String json) {
        return queries.parser()
                .parse(
                        "{'version':'semq/v1',".replace('\'', '"')
                                + json.substring(1).replace('\'', '"'));
    }

    Widget widget(String id, String kind, String json) {
        return new Widget(id, kind, "", query(json), null, Layout.defaultFor(kind), true, true);
    }

    static Widget text(String id, String text) {
        return new Widget(id, DashboardSpec.TEXT, "说明", null, text, null, false, false);
    }
}
