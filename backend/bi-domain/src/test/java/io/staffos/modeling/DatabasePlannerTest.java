package io.staffos.modeling;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.staffos.common.BiException;
import io.staffos.datasource.TableMeta;
import io.staffos.modeling.DatabasePlanner.Candidate;
import io.staffos.query.protocol.SemanticQuery;
import io.staffos.query.protocol.TimeSpec;
import io.staffos.semantic.model.Enums.AggFunction;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

class DatabasePlannerTest {
    private final ModelingFixture fx = new ModelingFixture();
    private final JdbcTemplate sql = new JdbcTemplate(fx.h2);
    private final DatabasePlanner planner =
            new DatabasePlanner(fx.service, fx.dataSources, fx.semantics);
    private static final String SOURCE = "warehouse";
    private static final String DOMAIN = "trade";
    private static final List<String> GOALS = List.of("按区看付款金额", "库存件数");

    @AfterEach
    void close() {
        fx.close();
    }

    private List<TableMeta> batch() {
        sql.execute(
                "CREATE TABLE p_dim(org_id INT, shop_id INT, market VARCHAR, contact_phone"
                        + " VARCHAR,PRIMARY KEY (org_id,shop_id))");
        sql.execute("COMMENT ON COLUMN p_dim.market IS '经营区域'");
        sql.execute("INSERT INTO p_dim VALUES (11,1,'东','private'),(22,1,'西',NULL)");
        sql.execute(
                "CREATE TABLE p_heads(order_id INT,org_id INT,shop_id INT,dt DATE, amount"
                        + " DECIMAL(12,2), channel VARCHAR,PRIMARY KEY(org_id,order_id),FOREIGN"
                        + " KEY(org_id,shop_id) REFERENCES p_dim(org_id,shop_id))");
        sql.execute("COMMENT ON COLUMN p_heads.amount IS '付款金额（元）'");
        sql.execute(
                "INSERT INTO p_heads VALUES (1,11,1,'2026-04-01',100,'A'),"
                        + " (2,11,1,'2026-04-02',50,'B'), (1,22,1,'2026-04-02',30,'A')");
        sql.execute(
                "CREATE TABLE p_items(order_id INT,org_id INT,line_id INT,dt DATE,qty INT, channel"
                    + " VARCHAR,PRIMARY KEY(org_id,order_id,line_id),FOREIGN KEY(org_id,order_id)"
                    + " REFERENCES p_heads(org_id,order_id))");
        sql.execute("COMMENT ON COLUMN p_items.qty IS '商品数量（件）'");
        sql.execute(
                "INSERT INTO p_items VALUES"
                        + " (1,11,1,'2026-04-01',1,'A'),(1,11,2,'2026-04-01',2,'A')");
        sql.execute(
                "CREATE TABLE p_refunds(refund_id INT PRIMARY KEY,org_id INT,order_id INT,dt DATE,"
                        + " amount DECIMAL(12,2),channel VARCHAR,FOREIGN KEY(org_id,order_id)"
                        + " REFERENCES p_heads(org_id,order_id))");
        sql.execute("COMMENT ON COLUMN p_refunds.amount IS '付款金额（元）'");
        sql.execute(
                "INSERT INTO p_refunds VALUES"
                    + " (1,11,1,'2026-04-01',10,'A'),(2,11,1,'2026-04-02',5,'A'),(3,11,1,'2026-05-02',20,'A')");
        sql.execute(
                "CREATE TABLE p_snapshot(item_id INT,dt DATE,stock_qty INT,PRIMARY"
                        + " KEY(item_id,dt))");
        sql.execute("COMMENT ON COLUMN p_snapshot.stock_qty IS '期末库存件数（件）'");
        sql.execute("INSERT INTO p_snapshot VALUES(1,'2026-04-01',10),(1,'2026-04-02',15)");
        sql.execute(
                "CREATE TABLE p_history(region_id INT,valid_from DATE,valid_until DATE,region_label"
                        + " VARCHAR)");
        sql.execute("CREATE TABLE p_bridge(one_id INT,two_id INT)");
        sql.execute("CREATE TABLE p_misc(notes VARCHAR)");
        sql.execute("CREATE TABLE p_dates(id INT PRIMARY KEY,dt DATE,other_date DATE,qty INT)");
        return tables();
    }

    private List<TableMeta> tables() {
        fx.dataSources.sync("*", SOURCE);
        return fx.dataSources.tables("acme", SOURCE).stream()
                .filter(t -> t.name().startsWith("p_"))
                .toList();
    }

    private List<Candidate> plan(List<TableMeta> batch, boolean probe) {
        return planner.analyze(ModelingFixture.SAM, SOURCE, DOMAIN, batch, probe, GOALS, n -> {});
    }

    private static Candidate named(List<Candidate> plans, String name) {
        return plans.stream().filter(c -> c.table().endsWith(name)).findFirst().orElseThrow();
    }

    private DatasetRecord apply(List<TableMeta> tables, boolean probe, Candidate item) {
        return planner.apply(ModelingFixture.SAM, SOURCE, DOMAIN, tables, probe, GOALS, item);
    }

    @Test
    void dateAndAnonymousNumbersDoNotProveAnEvent() {
        sql.execute("CREATE TABLE p_ambiguous(k1 INT, value_01 NUMERIC, logged DATE, attr_2 INT)");
        sql.execute("INSERT INTO p_ambiguous VALUES (8,5,CURRENT_DATE,4),(8,5,CURRENT_DATE,4)");
        sql.execute("CREATE TABLE p_labeled(x INT, field_1 DATE, val_2 DECIMAL(12,2))");
        sql.execute("COMMENT ON COLUMN p_labeled.val_2 IS '验收数量（捆）'");
        var batch = tables();
        for (boolean probe : List.of(false, true)) {
            var proposals = plan(batch, probe);
            var anonymous = named(proposals, "p_ambiguous");
            assertThat(anonymous.status()).isEqualTo("REVIEW");
            assertThatThrownBy(() -> apply(batch, probe, anonymous))
                    .isInstanceOf(BiException.class);
            var clear = named(proposals, "p_labeled");
            assertThat(clear.status()).as("%s", clear).isEqualTo("READY");
            assertThat(clear.metrics()).anyMatch(m -> m.contains("SUM") && m.contains("捆"));
        }
        assertThat(fx.store.records).isEmpty();
    }

    @Test
    void preservesCountingUnitsWithoutConflatingPackagingOrPrice() {
        for (String unit : List.of("枝", "朵", "袋", "桶", "罐", "捆")) {
            assertThat(ColumnComment.measure("计入数量（" + unit + "）").unit()).isEqualTo(unit);
            assertThat(UnitEvidence.same(unit, "箱")).isFalse();
        }
        assertThat(ColumnComment.measure("投放数量（可选）").unit()).isEmpty();
    }

    @Test
    void publishesIndependentFactsAndReconcilesCompositeKeysAndTimeWindows() {
        var tables = batch();
        var candidates = plan(tables, true);
        assertThat(fx.store.records).isEmpty();
        assertThat(candidates).hasSize(9);
        assertThat(candidates.toString()).doesNotContain("contact_phone", "private");
        assertThat(named(candidates, "p_history").role()).isEqualTo("HISTORY");
        assertThat(named(candidates, "p_bridge").role()).isEqualTo("BRIDGE");
        assertThat(named(candidates, "p_misc").role()).isEqualTo("UNKNOWN");
        assertThat(named(candidates, "p_dates").status()).isEqualTo("REVIEW");
        assertThat(named(candidates, "p_dim").status()).isEqualTo("REFERENCE");
        var heads = named(candidates, "p_heads");
        var refunds = named(candidates, "p_refunds");
        var items = named(candidates, "p_items");
        var stock = named(candidates, "p_snapshot");
        assertThat(stock.role()).isEqualTo("SNAPSHOT");
        assertThat(heads.relations())
                .singleElement()
                .asString()
                .contains("外键", "shop_id", "org_id");
        assertThat(heads.goals()).contains("按区看付款金额");
        assertThat(items.relations()).isEmpty();
        assertThat(refunds.relations()).isEmpty();
        var drafts = new ArrayList<DatasetRecord>();
        for (var c : List.of(heads, items, refunds, stock)) {
            assertThat(c.status()).as(c.toString()).isEqualTo("READY");
            assertThat(c.metrics()).as(c.toString()).isNotEmpty();
            drafts.add(apply(tables, true, c));
        }
        assertThat(drafts).extracting(DatasetRecord::key).doesNotHaveDuplicates();
        assertThat(
                        drafts.stream()
                                .flatMap(r -> r.draft().dimensions().stream())
                                .map(DatasetSpec.DimensionSpec::key)
                                .toList())
                .doesNotHaveDuplicates();
        assertThat(
                        drafts.stream()
                                .flatMap(r -> r.draft().metrics().stream())
                                .map(DatasetSpec.MetricSpec::key)
                                .toList())
                .doesNotHaveDuplicates();
        assertThat(drafts.getFirst().draft().joins())
                .singleElement()
                .satisfies(j -> assertThat(j.keys()).hasSize(2));
        assertThat(drafts.getFirst().draft().grainEvidence().fields())
                .containsExactly("org_id", "order_id");
        for (var d : drafts) {
            fx.service.publish("acme", "sam", d.key(), d.version());
        }
        var head = drafts.getFirst().draft();
        String market = head.field("market").orElseThrow().dimension();
        assertThat(values(head, 4, List.of(SemanticQuery.DimensionRef.of(market))))
                .containsExactlyInAnyOrder(150, 30);
        int paid = values(head, 4, List.of()).getFirst();
        var back = drafts.get(2).draft();
        assertThat(paid).isEqualTo(180);
        assertThat(paid - values(back, 4, List.of()).getFirst()).isEqualTo(165);
        assertThat(paid - values(back, 5, List.of()).getFirst()).isEqualTo(145);
        assertThat(values(drafts.getLast().draft(), 4, List.of())).containsExactly(15);
    }

    private List<Integer> values(
            DatasetSpec draft, int through, List<SemanticQuery.DimensionRef> dimensions) {
        String key =
                draft.metrics().stream()
                        .filter(m -> m.aggregation().function() == AggFunction.SUM)
                        .findFirst()
                        .orElseThrow()
                        .key();
        var period =
                TimeSpec.TimeRange.absolute(
                        LocalDate.of(2026, 4, 1), LocalDate.of(2026, through, 30));
        var query =
                new SemanticQuery(
                        SemanticQuery.VERSION,
                        null,
                        List.of(SemanticQuery.MetricRef.of(key)),
                        List.of(),
                        dimensions,
                        null,
                        null,
                        new TimeSpec(null, null, period, List.of(), null, null),
                        List.of(),
                        100,
                        null);
        return fx.queries.execute(query, ModelingFixture.ADMIN).rows().stream()
                .map(row -> ((Number) row.get(key)).intValue())
                .toList();
    }

    @Test
    void metadataModeDoesNotTouchWarehouseAndOnlyCreatesReviewedDraft() {
        var all = batch();
        sql.execute("DROP TABLE p_snapshot");
        var plans = plan(all, false);
        var snapshot = named(plans, "p_snapshot");
        assertThat(snapshot.metrics()).isNotEmpty();
        var selected = named(plans, "p_heads");
        var saved = apply(all, false, selected);
        assertThat(saved.draft().joins()).isEmpty();
        assertThat(saved.draft().grainEvidence()).isNull();
        assertThat(saved.draft().metrics()).isNotEmpty();
        assertThat(fx.store.records).hasSize(1);
        assertThatThrownBy(() -> apply(all, false, selected)).isInstanceOf(BiException.class);
        assertThatThrownBy(() -> apply(all, true, selected)).isInstanceOf(BiException.class);
        assertThatThrownBy(() -> apply(all, false, named(plans, "p_bridge")))
                .isInstanceOf(BiException.class);
        assertThat(fx.store.records).hasSize(1);
    }

    @Test
    void ambiguousTablesStayIsolatedAndTruncationNeverAddsUnseenJoins() {
        var all = batch();
        var head = all.stream().filter(t -> t.name().equals("p_items")).findFirst().orElseThrow();
        var duplicate =
                new TableMeta("other", head.name(), head.type(), head.remarks(), head.columns());
        var scope = new ArrayList<>(all);
        scope.add(duplicate);
        var sync = fx.dataSourceStore.records.get(SOURCE).lastSync();
        fx.dataSourceStore.replaceTables(
                SOURCE,
                scope,
                new io.staffos.datasource.SyncSummary(
                        sync.at(),
                        sync.tables(),
                        sync.columns(),
                        sync.added(),
                        sync.removed(),
                        sync.changed(),
                        true,
                        sync.millis(),
                        sync.changedAt(),
                        sync.changes()));
        var plans = plan(scope, false);
        assertThat(plans.stream().filter(c -> c.table().endsWith("p_items")).toList())
                .hasSize(2)
                .allMatch(c -> c.status().equals("BLOCKED"));
        var standalone = named(plans, "p_heads");
        assertThat(standalone.status()).isEqualTo("READY");
        assertThat(standalone.warnings()).anyMatch(w -> w.contains("截断"));
        assertThat(standalone.relations()).isEmpty();
        assertThat(apply(scope, false, standalone).draft().joins()).isEmpty();
        assertThat(named(plan(scope, true), "p_heads").relations()).isEmpty();
    }

    @Test
    void datedPartitionsAndVersionFamiliesRemainSeparate() {
        sql.execute("CREATE TABLE p_depot(depot_id INT PRIMARY KEY, district VARCHAR)");
        sql.execute(
                "CREATE TABLE p_activity_202604(depot_id INT, dt DATE, fee DECIMAL, FOREIGN KEY"
                        + " (depot_id) REFERENCES p_depot(depot_id))");
        sql.execute(
                "CREATE TABLE p_activity_v2(depot_id INT, dt DATE, fee DECIMAL, FOREIGN KEY"
                        + " (depot_id) REFERENCES p_depot(depot_id))");
        var all = tables();
        var plans = plan(all, true);
        for (String name : List.of("p_activity_202604", "p_activity_v2")) {
            var c = named(plans, name);
            assertThat(c.relations()).isEmpty();
            assertThat(c.warnings()).anyMatch(w -> w.contains("分区"));
        }
    }

    @Test
    void scopeMetadataAndCancellationAreRecheckedBeforeWriting() {
        var all = batch();
        var restricted = all.stream().filter(t -> t.name().equals("p_heads")).toList();
        var heads = named(plan(restricted, true), "p_heads");
        assertThat(heads.relations()).isEmpty();
        assertThatThrownBy(() -> apply(all, true, heads)).isInstanceOf(BiException.class);
        assertThatThrownBy(() ->
                        planner.apply(
                                ModelingFixture.ADMIN,
                                SOURCE,
                                DOMAIN,
                                restricted,
                                true,
                                GOALS,
                                heads))
                .isInstanceOf(BiException.class);
        var calls = new AtomicInteger();
        assertThatThrownBy(() ->
                        planner.analyze(
                                ModelingFixture.SAM,
                                SOURCE,
                                DOMAIN,
                                restricted,
                                true,
                                GOALS,
                                n -> {
                                    if (calls.incrementAndGet() == 3) {
                                        throw new CancellationException();
                                    }
                                }))
                .isInstanceOf(CancellationException.class);
        assertThatThrownBy(() ->
                        planner.apply(
                                ModelingFixture.SAM,
                                SOURCE,
                                DOMAIN,
                                restricted,
                                true,
                                GOALS,
                                heads,
                                () -> {
                                    throw new CancellationException();
                                }))
                .isInstanceOf(CancellationException.class);
        sql.execute("ALTER TABLE p_heads ADD another_column INT");
        tables();
        assertThatThrownBy(() -> apply(restricted, true, heads)).isInstanceOf(BiException.class);
        assertThat(fx.store.records).isEmpty();
    }
}
