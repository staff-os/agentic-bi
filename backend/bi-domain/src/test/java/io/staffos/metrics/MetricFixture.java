package io.staffos.metrics;

import io.micrometer.observation.ObservationRegistry;
import io.staffos.common.Scope;
import io.staffos.common.mask.MaskPattern;
import io.staffos.query.QueryLimits;
import io.staffos.query.QueryService;
import io.staffos.query.acl.DatasetPolicies;
import io.staffos.query.acl.DatasetPolicy;
import io.staffos.query.acl.PermissionEngine;
import io.staffos.query.compile.SemanticCompiler;
import io.staffos.query.demo.DemoModel;
import io.staffos.query.demo.DemoWarehouse;
import io.staffos.query.exec.JdbcQueryExecutor;
import io.staffos.query.result.ResultCache;
import io.staffos.query.result.ResultStore;
import io.staffos.query.time.TimeResolver;
import io.staffos.semantic.model.Dataset;
import io.staffos.semantic.model.Enums.SemanticType;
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
import java.util.Optional;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.IntToDoubleFunction;
import org.h2.jdbcx.JdbcDataSource;
import org.springframework.jdbc.core.JdbcTemplate;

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
    final JdbcDataSource warehouse = new JdbcDataSource();
    private DatasetPolicy tradePolicy = DatasetPolicy.OPEN;
    final QueryService queries;
    final MetricService service;

    MetricFixture() {
        this(QueryLimits.DEFAULTS);
    }

    MetricFixture(QueryLimits limits) {
        Clock queryClock = Clock.fixed(ANCHOR.atTime(10, 0).toInstant(ZoneOffset.ofHours(8)), ZONE);
        warehouse.setURL(
                "jdbc:h2:mem:metrics"
                        + System.identityHashCode(this)
                        + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH;DB_CLOSE_DELAY=-1");
        DemoWarehouse.load(warehouse, ANCHOR);
        DatasetPolicies policies =
                new DatasetPolicies() {
                    @Override
                    public Optional<DatasetPolicy> find(String tenant, String dataset) {
                        return "ds_trade".equals(dataset)
                                ? Optional.of(tradePolicy)
                                : Optional.empty();
                    }

                    @Override
                    public long revision(String tenant) {
                        return 0;
                    }
                };
        queries =
                new QueryService(
                        semantics,
                        new SemanticCompiler(
                                new PermissionEngine(policies),
                                new TimeResolver(queryClock, ZONE, 1)),
                        new JdbcQueryExecutor(Map.of("warehouse", warehouse)),
                        new ResultCache(queryClock, Duration.ofMinutes(10), 100),
                        new ResultStore(100),
                        limits,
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

    /** 上周一新增若干渠道，每个渠道一笔成交，金额由 {@code amount} 按序号（从 1 开始）给出。 */
    void addChannels(int count, IntToDoubleFunction amount) {
        JdbcTemplate jdbc = new JdbcTemplate(warehouse);
        for (int i = 1; i <= count; i++) {
            jdbc.update(
                    "INSERT INTO fct_trade_di VALUES (?, 'SH', ?, ?, 0, 1, 1, 1, 0, '13800000000')",
                    DemoWarehouse.lastWeekMonday(ANCHOR),
                    "渠道%03d".formatted(i),
                    amount.applyAsDouble(i));
        }
    }

    /** 交易表增加结算日期。新增渠道中序号不超过 {@code late} 的晚一周结算，其余当天结算。 */
    void addSettlementDate(int late) {
        JdbcTemplate jdbc = new JdbcTemplate(warehouse);
        jdbc.execute("ALTER TABLE fct_trade_di ADD COLUMN settle_dt DATE");
        jdbc.update(
                "UPDATE fct_trade_di SET settle_dt = CASE WHEN channel BETWEEN '渠道001' AND ? THEN"
                        + " dt + 7 ELSE dt END",
                "渠道%03d".formatted(late));
        changeTradeFields(fields ->
                fields.add(
                        new Dataset.DatasetField(
                                "settle_dt",
                                "f.settle_dt",
                                "date",
                                SemanticType.TIME,
                                0,
                                null,
                                "结算日期")));
    }

    /** 渠道的密级调到所有人之上，按 {@code mask} 脱敏显示。 */
    void maskChannels(MaskPattern mask) {
        changeTradeFields(fields ->
                fields.replaceAll(x ->
                        "channel".equals(x.key())
                                ? new Dataset.DatasetField(
                                        x.key(),
                                        x.expr(),
                                        x.dataType(),
                                        x.semanticType(),
                                        4,
                                        x.dimension(),
                                        x.description())
                                : x));
        tradePolicy =
                new DatasetPolicy(
                        false,
                        DatasetPolicy.Unmatched.NONE,
                        DatasetPolicy.Targets.NOBODY,
                        List.of(),
                        List.of(new DatasetPolicy.ColumnMask("channel", mask)));
    }

    private void changeTradeFields(Consumer<List<Dataset.DatasetField>> change) {
        Dataset d = semantics.current().dataset("ds_trade").orElseThrow();
        List<Dataset.DatasetField> fields = new ArrayList<>(d.fields());
        change.accept(fields);
        semantics.update(b ->
                b.putDataset(
                        new Dataset(
                                d.key(),
                                d.name(),
                                d.domain(),
                                d.type(),
                                d.grain(),
                                d.dataSource(),
                                d.baseTable(),
                                d.baseAlias(),
                                d.joins(),
                                d.timeField(),
                                d.freshnessSla(),
                                fields,
                                d.baseSql(),
                                d.family(),
                                List.of())));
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
