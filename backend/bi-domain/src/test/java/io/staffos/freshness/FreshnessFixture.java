package io.staffos.freshness;

import io.staffos.datasource.ConnectionSettings;
import io.staffos.datasource.DataSourceDraft;
import io.staffos.datasource.DataSourceService;
import io.staffos.datasource.DataSourceType;
import io.staffos.datasource.crypto.SecretCipher;
import io.staffos.datasource.jdbc.ConnectionPools;
import io.staffos.datasource.jdbc.ConnectionTester;
import io.staffos.datasource.jdbc.HostPolicy;
import io.staffos.query.demo.DemoModel;
import io.staffos.query.exec.JdbcQueryExecutor;
import io.staffos.semantic.model.Dataset;
import io.staffos.semantic.model.Dataset.DatasetField;
import io.staffos.semantic.model.Enums.Cardinality;
import io.staffos.semantic.model.Enums.DatasetType;
import io.staffos.semantic.model.Enums.SemanticType;
import io.staffos.semantic.model.TableFamily;
import io.staffos.semantic.model.TimePartitionBinding;
import io.staffos.semantic.service.InMemorySemanticRepository;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executor;

/** A sales database with daily data up to the day before the anchor, as a non-built-in source. */
final class FreshnessFixture implements AutoCloseable {
    static final LocalDate ANCHOR = LocalDate.of(2026, 12, 15);
    static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    static final String TENANT = "t1";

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

        void at(LocalDate day, int hour, int minute) {
            now = day.atTime(hour, minute).toInstant(ZoneOffset.ofHours(8));
        }
    }

    final MutableClock clock = new MutableClock(Instant.EPOCH);
    final String db = "fresh" + System.identityHashCode(this);
    final Connection keepAlive;
    final DataSourceService dataSources;
    final InMemorySemanticRepository semantics;
    final MemoryFreshnessStore store;
    final FreshnessService service;
    final List<String> notices = new ArrayList<>();
    final List<String> notified = new ArrayList<>();
    final List<SyncRun> finished = new ArrayList<>();

    /** Runs background syncs at once; tests replace it to look at one that is still running. */
    Executor background = Runnable::run;

    final SyncService sync;

    FreshnessFixture() throws SQLException {
        clock.at(ANCHOR, 10, 0);
        keepAlive =
                DriverManager.getConnection(
                        "jdbc:h2:mem:" + db + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE",
                        "sa",
                        "pw");
        sql(
                "CREATE TABLE fct (dt DATE, region_code VARCHAR(8), amount DECIMAL(10,2))",
                "CREATE TABLE dim (region_code VARCHAR(8), area VARCHAR(8))",
                "INSERT INTO dim VALUES ('e', '华东')",
                "INSERT INTO fct VALUES (DATE '2026-12-13', 'e', 1), (DATE '2026-12-14', 'e', 2)");
        var sources = new MemoryDataSourceStore();
        store = new MemoryFreshnessStore(sources);
        dataSources =
                new DataSourceService(
                        sources,
                        new SecretCipher(Base64.getEncoder().encodeToString(new byte[32])),
                        new ConnectionTester(new HostPolicy(List.of(), true), clock),
                        new ConnectionPools(),
                        key -> List.of(),
                        new DataSourceService.Options(true, 100, 50, Duration.ofSeconds(5)),
                        clock);
        dataSources.create(
                TENANT,
                "sam",
                new DataSourceDraft(
                        "sales",
                        "销售库",
                        "",
                        DataSourceType.H2,
                        new ConnectionSettings(null, null, db, null, "sa", null, null, 2, Map.of()),
                        "pw"));
        semantics = new InMemorySemanticRepository(DemoModel.load(ANCHOR));
        declare("T+1 06:00");
        service =
                new FreshnessService(
                        semantics,
                        new JdbcQueryExecutor(dataSources::pool),
                        store,
                        clock,
                        ZONE,
                        Duration.ofMinutes(10));
        sync =
                new SyncService(
                        dataSources,
                        semantics,
                        store,
                        new FreshnessNotifier() {
                            @Override
                            public void structureChanged(
                                    String tenant,
                                    String source,
                                    String sourceName,
                                    Dataset ds,
                                    List<String> problems) {
                                notified.add(tenant);
                                notices.add(
                                        sourceName
                                                + "/"
                                                + ds.key()
                                                + ": "
                                                + String.join("；", problems));
                            }

                            @Override
                            public void syncFinished(String tenant, SyncRun run) {
                                finished.add(run);
                            }
                        },
                        clock,
                        ZONE,
                        task -> background.execute(task));
    }

    static Dataset dataset(String sla) {
        return new Dataset(
                "ds_sales",
                "销售日汇总",
                "trade",
                DatasetType.STAR,
                "日",
                "sales",
                "fct",
                "f",
                List.of(
                        new Dataset.Join(
                                "dim",
                                "d",
                                "f.region_code = d.region_code",
                                Cardinality.MANY_TO_ONE)),
                "dt",
                sla,
                List.of(
                        new DatasetField("dt", "f.dt", "date", SemanticType.TIME, 0, null, "统计日期"),
                        new DatasetField(
                                "area", "d.area", "varchar", SemanticType.DIMENSION, 0, null, "大区"),
                        new DatasetField(
                                "amount",
                                "f.amount",
                                "decimal",
                                SemanticType.MEASURE,
                                0,
                                null,
                                "")),
                null,
                null,
                List.of());
    }

    /** 销售数据集，2026-12-01 之前读取 {@code old}。 */
    static Dataset segmented(String old) {
        Dataset d = dataset("T+1 06:00");
        LocalDate cut = LocalDate.of(2026, 12, 1);
        return new Dataset(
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
                d.fields(),
                null,
                new TableFamily(
                        List.of(
                                new TimePartitionBinding(old, null, cut.minusDays(1), null),
                                new TimePartitionBinding("fct", cut, null, null)),
                        List.of("dt", "region_code", "amount")),
                List.of());
    }

    /** Publishes the sales dataset with the given update time, next to the demo datasets. */
    void declare(String sla) {
        publish(dataset(sla));
    }

    /** Publishes a dataset in place of the sales dataset. */
    void publish(Dataset sales) {
        List<Dataset> all = new ArrayList<>();
        for (Dataset d : semantics.current().datasets()) {
            if (!d.key().equals("ds_sales")) {
                all.add(d);
            }
        }
        all.add(sales);
        semantics.update(b -> {
            if (!b.hasDataSource("sales")) {
                b.putDataSource(new io.staffos.semantic.model.DataSource("sales", "h2", ""));
            }
            return b.datasets(all);
        });
    }

    void sql(String... statements) throws SQLException {
        try (Statement s = keepAlive.createStatement()) {
            for (String q : statements) {
                s.execute(q);
            }
        }
    }

    @Override
    public void close() throws SQLException {
        dataSources.close();
        keepAlive.close();
    }
}
