package io.staffos.monitor;

import io.micrometer.observation.ObservationRegistry;
import io.staffos.common.Scope;
import io.staffos.common.directory.UserDirectory;
import io.staffos.common.directory.UserProfile;
import io.staffos.dashboard.DashboardCodec;
import io.staffos.dashboard.DashboardRecord;
import io.staffos.dashboard.DashboardService;
import io.staffos.dashboard.DashboardSpec;
import io.staffos.dashboard.DashboardSpec.DimensionFilter;
import io.staffos.dashboard.DashboardSpec.Filters;
import io.staffos.dashboard.DashboardSpec.Layout;
import io.staffos.dashboard.DashboardSpec.TimeFilter;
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
import io.staffos.query.protocol.TimeSpec.TimeRange;
import io.staffos.query.result.ResultCache;
import io.staffos.query.result.ResultStore;
import io.staffos.query.time.TimeResolver;
import io.staffos.semantic.model.SemanticModel;
import io.staffos.semantic.service.InMemorySemanticRepository;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.UnaryOperator;
import org.h2.jdbcx.JdbcDataSource;

/** The demo warehouse and model, dashboards, a user directory and in-memory stores. */
final class MonitorFixture {
    /** A Tuesday. */
    static final LocalDate ANCHOR = LocalDate.of(2026, 12, 15);

    static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    static final String TENANT = "acme";
    static final Scope ALICE =
            new Scope(TENANT, "w", "alice", Set.of("analyst"), Map.of("area", List.of("华东")), 1);
    static final Scope BOB =
            new Scope(TENANT, "w", "bob", Set.of("analyst"), Map.of("area", List.of("华南")), 1);
    static final Scope GUEST =
            new Scope(TENANT, "w", "guest", Set.of("viewer"), Map.of("area", List.of("华东")), 0);
    static final Scope SAM =
            new Scope(
                    TENANT,
                    "w",
                    "sam",
                    Set.of("analyst", Scope.DATA_STEWARD, "supply_analyst"),
                    Map.of("area", List.of("华东", "华南", "华北")),
                    2);
    static final Scope ADMIN = new Scope(TENANT, "w", "root", Set.of(Scope.ADMIN), Map.of(), 3);

    final MutableClock clock =
            new MutableClock(ANCHOR.atTime(10, 0).toInstant(ZoneOffset.ofHours(8)), ZONE);
    final InMemorySemanticRepository semantics;
    final QueryService queries;
    final DashboardService dashboards;
    final DashboardCodec dashboardCodec;
    final MemoryDirectory directory = new MemoryDirectory();
    final MemoryMonitorStore store = new MemoryMonitorStore();
    final MemoryInbox inbox = new MemoryInbox();
    final List<String> mails = new ArrayList<>();
    final MonitorService service;
    final InboxService inboxService;

    MonitorFixture() {
        this(QueryLimits.DEFAULTS);
    }

    MonitorFixture(QueryLimits limits) {
        this(DatasetPolicies.NONE, UnaryOperator.identity(), limits);
    }

    /** With dataset policies and an adjusted demo model. */
    MonitorFixture(DatasetPolicies policies, UnaryOperator<SemanticModel> model) {
        this(policies, model, QueryLimits.DEFAULTS);
    }

    private MonitorFixture(
            DatasetPolicies policies, UnaryOperator<SemanticModel> model, QueryLimits limits) {
        semantics = new InMemorySemanticRepository(model.apply(DemoModel.load(ANCHOR)));
        JdbcDataSource h2 = new JdbcDataSource();
        h2.setURL(
                "jdbc:h2:mem:mon"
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
                        limits,
                        ObservationRegistry.NOOP);
        dashboards =
                new DashboardService(
                        new MemoryDashboards(),
                        semantics,
                        queries,
                        new ExportGuard(DatasetPolicies.NONE, semantics),
                        clock);
        dashboardCodec = new DashboardCodec(queries.parser());
        for (Scope s : List.of(ALICE, BOB, GUEST, SAM, ADMIN)) {
            directory.record(
                    new UserProfile(
                            s,
                            s.userId() + "名",
                            s.userId().equals("guest") ? null : s.userId() + "@example.com",
                            clock.instant()));
        }
        service =
                new MonitorService(
                        store,
                        inbox,
                        directory,
                        (item, subject, body, emails) -> mails.add(subject + " -> " + emails),
                        dashboards,
                        queries,
                        semantics,
                        clock,
                        ZONE);
        inboxService = new InboxService(inbox, clock);
    }

    SemanticQuery query(String json) {
        return queries.parser()
                .parse(
                        "{'version':'semq/v1',".replace('\'', '"')
                                + json.substring(1).replace('\'', '"'));
    }

    Widget widget(String id, String kind, String title, String json) {
        return new Widget(id, kind, title, query(json), null, new Layout(6, "M"), true, true);
    }

    /**
     * A dashboard published by sam and visible to the team: last week's GMV, GMV by area, a supply
     * widget and a note; filters on time and channel.
     */
    String weekly() {
        DashboardRecord r = dashboards.create(SAM, "经营周报", null);
        DashboardSpec spec =
                new DashboardSpec(
                        "经营周报",
                        "",
                        new Filters(
                                new TimeFilter(TimeRange.relative("last_week", null)),
                                List.of(new DimensionFilter("channel", List.of()))),
                        List.of(
                                widget(
                                        "kpi",
                                        DashboardSpec.KPI,
                                        "上周GMV",
                                        "{'metrics':['gmv'],'time':{'range':{'relative':'last_week'},'compare':['wow']}}"),
                                widget(
                                        "area",
                                        DashboardSpec.BAR,
                                        "各大区GMV",
                                        "{'metrics':['gmv'],'dimensions':['area'],'time':{'range':{'relative':'last_week'}}}"),
                                widget(
                                        "stock",
                                        DashboardSpec.KPI,
                                        "期末库存",
                                        "{'metrics':['stock_qty'],'time':{'range':{'relative':'last_week'}}}"),
                                new Widget(
                                        "note",
                                        DashboardSpec.TEXT,
                                        "说明",
                                        null,
                                        "数字按你的数据权限计算",
                                        null,
                                        false,
                                        false)));
        DashboardRecord saved = dashboards.save(SAM, r.id(), r.version(), spec);
        DashboardRecord shared =
                dashboards.setVisibility(SAM, saved.id(), DashboardRecord.Visibility.TENANT);
        dashboards.publish(SAM, shared.id(), shared.version());
        return r.id();
    }

    /** A clock tests can move. */
    static final class MutableClock extends Clock {
        private Instant now;
        private final ZoneId zone;

        MutableClock(Instant now, ZoneId zone) {
            this.now = now;
            this.zone = zone;
        }

        void set(Instant at) {
            now = at;
        }

        void advance(Duration d) {
            now = now.plus(d);
        }

        @Override
        public ZoneId getZone() {
            return zone;
        }

        @Override
        public Clock withZone(ZoneId z) {
            return new MutableClock(now, z);
        }

        @Override
        public Instant instant() {
            return now;
        }
    }

    static final class MemoryDirectory implements UserDirectory {
        final Map<String, UserProfile> users = new LinkedHashMap<>();

        @Override
        public void record(UserProfile p) {
            users.put(p.tenant() + "/" + p.userId(), p);
        }

        @Override
        public Optional<UserProfile> find(String tenant, String userId) {
            return Optional.ofNullable(users.get(tenant + "/" + userId));
        }

        @Override
        public List<UserProfile> list(String tenant) {
            return users.values().stream().filter(p -> p.tenant().equals(tenant)).toList();
        }
    }
}
