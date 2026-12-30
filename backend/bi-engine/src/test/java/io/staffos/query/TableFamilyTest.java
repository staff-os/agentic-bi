package io.staffos.query;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.staffos.common.BiException;
import io.staffos.common.Scope;
import io.staffos.query.acl.DatasetPolicies;
import io.staffos.query.acl.DatasetPolicy;
import io.staffos.query.compile.CaliberTimeline;
import io.staffos.query.compile.CompiledQuery;
import io.staffos.query.compile.Dialect;
import io.staffos.query.compile.ProfileSql;
import io.staffos.query.compile.SemanticCompiler;
import io.staffos.query.demo.DemoModel;
import io.staffos.semantic.model.DataSource;
import io.staffos.semantic.model.Dataset;
import io.staffos.semantic.model.Dataset.DatasetField;
import io.staffos.semantic.model.Enums.SemanticType;
import io.staffos.semantic.model.PhysicalTable;
import io.staffos.semantic.model.SemanticModel;
import io.staffos.semantic.model.TableFamily;
import io.staffos.semantic.model.TimePartitionBinding;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeSet;
import java.util.function.UnaryOperator;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.jdbc.core.JdbcTemplate;

/** 把演示交易表和库存表按日期拆成新旧两张。两张表都在对方的日期里放了错误数据，拆分后的结果仍须与拆分前逐项一致。 */
class TableFamilyTest {
    /** 上周（12-07 至 12-13）中间切换。 */
    static final LocalDate CUTOVER = LocalDate.of(2026, 12, 10);

    private static final Scope ROOT = DemoModel.admin("root");
    private static final QueryFixture WHOLE = QueryFixture.shared();
    private static final QueryFixture SPLIT = split(DatasetPolicies.NONE, "DATE");
    private static final QueryFixture TIMESTAMPS = split(DatasetPolicies.NONE, "TIMESTAMP");

    private static QueryFixture split(DatasetPolicies policies, String type) {
        QueryFixture f = new QueryFixture(policies, m -> family(m, type));
        JdbcTemplate db = new JdbcTemplate(f.dataSource);
        for (String table : List.of("fct_trade_di", "fct_inventory_di")) {
            if (!type.equals("DATE")) {
                db.execute("ALTER TABLE " + table + " ALTER COLUMN dt SET DATA TYPE TIMESTAMP");
                db.execute("UPDATE " + table + " SET dt = DATEADD(MINUTE, 1439, dt)");
            }
            db.execute("CREATE TABLE " + table + "_new AS SELECT * FROM " + table);
        }
        String day = "CAST(dt AS DATE)";
        // 旧表切换后仍有脏数据，新表补录了切换前的数据：都不能计入。
        db.update("UPDATE fct_trade_di SET pay_amount = 1e9 WHERE " + day + " >= ?", CUTOVER);
        db.update("UPDATE fct_trade_di_new SET pay_amount = 1e9 WHERE " + day + " < ?", CUTOVER);
        db.update("UPDATE fct_inventory_di SET stock_qty = 1e9 WHERE " + day + " >= ?", CUTOVER);
        db.update("UPDATE fct_inventory_di_new SET stock_qty = 1e9 WHERE " + day + " < ?", CUTOVER);
        return f;
    }

    private static SemanticModel family(SemanticModel m, String type) {
        SemanticModel.Builder b = m.toBuilder();
        for (String key : List.of("ds_trade", "ds_inventory")) {
            Dataset d = m.dataset(key).orElseThrow();
            b.putDataset(
                    with(
                            typed(d, type),
                            segment(d.baseTable(), null, CUTOVER.minusDays(1)),
                            segment(d.baseTable() + "_new", CUTOVER, null)));
            m.table(d.dataSource(), d.baseTable())
                    .ifPresent(t ->
                            b.putTable(
                                    new PhysicalTable(
                                            t.dataSource(),
                                            t.name() + "_new",
                                            t.description(),
                                            t.columns(),
                                            t.rowPolicies())));
        }
        return b.build();
    }

    private static Dataset typed(Dataset d, String type) {
        List<DatasetField> fields =
                d.fields().stream()
                        .map(f ->
                                f.semanticType() != SemanticType.TIME
                                        ? f
                                        : new DatasetField(
                                                f.key(),
                                                f.expr(),
                                                type,
                                                f.semanticType(),
                                                f.sensitivity(),
                                                f.dimension(),
                                                f.description()))
                        .toList();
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
                fields,
                null,
                d.family(),
                List.of());
    }

    private static TimePartitionBinding segment(String table, LocalDate from, LocalDate to) {
        return new TimePartitionBinding(table, from, to, "");
    }

    private static Dataset with(Dataset d, TimePartitionBinding... segments) {
        var columns = new TreeSet<String>();
        List<String> text = new ArrayList<>(d.fields().stream().map(DatasetField::expr).toList());
        d.joins().forEach(j -> text.add(j.on()));
        Matcher m =
                Pattern.compile("\\b" + d.baseAlias() + "\\.([a-z_0-9]+)")
                        .matcher(String.join(" ", text));
        while (m.find()) {
            columns.add(m.group(1));
        }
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
                new TableFamily(List.of(segments), List.copyOf(columns)),
                List.of());
    }

    private static CompiledQuery compile(UnaryOperator<Dataset> change, String query) {
        SemanticModel m = SPLIT.semantics.current();
        Dataset d = m.dataset("ds_trade").orElseThrow();
        return SPLIT.compiler.compile(
                Q.of(query),
                m.toBuilder().putDataset(change.apply(d)).build(),
                ROOT,
                new SemanticCompiler.Limits(1000, 10000));
    }

    private static CompiledQuery compile(String query) {
        return compile(d -> d, query);
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                // 跨段：合计、按日、按周、分组、筛选、去重计数、比率、合计行
                "{'metrics':['gmv','order_cnt','pay_cvr'],'time':{'range':{'relative':'last_week'}}}",
                "{'metrics':['gmv'],'time':{'grain':'day','range':{'relative':'last_week'}}}",
                "{'metrics':['gmv','pay_cvr'],'dimensions':['channel','area'],"
                        + "'filters':{'field':'area','op':'in','value':['华东','华南']},"
                        + "'time':{'grain':'week','range':{'relative':'last_n_weeks','n':3}},"
                        + "'options':{'rollup':'total'}}",
                // 只命中新表，只命中旧表
                "{'metrics':['gmv'],'time':{'range':{'relative':'yesterday'}}}",
                "{'metrics':['gmv'],'time':{'grain':'day','range':{'relative':'last_month'}}}",
                // 本期跨段、对比期在旧表；同比
                "{'metrics':['gmv'],'dimensions':['area'],"
                        + "'time':{'range':{'relative':'last_week'},'compare':['wow','yoy']}}",
                // 未指定时间的经营月累计和最新库存也要按日期选对实际底表
                "{'metrics':['gmv'],'dimensions':['channel']}",
                "{'metrics':['stock_qty'],'dimensions':['area']}",
                // 半可加指标取期末值，子查询同样分段
                "{'metrics':['stock_qty'],'time':{'range':{'relative':'last_week'}}}",
                "{'metrics':['stock_qty'],'dimensions':['area'],"
                        + "'time':{'grain':'day','range':{'relative':'last_week'}}}",
                "{'metrics':['gmv','stock_qty'],'dimensions':['area'],"
                        + "'time':{'range':{'relative':'last_month'},'compare':['mom']}}",
                // 只看工作日
                "{'metrics':['gmv'],'time':{'range':{'relative':'last_week'},'days':'workday'}}"
            })
    void answersMatchTheUnsplitTable(String query) {
        List<Map<String, Object>> expected = WHOLE.service.execute(Q.of(query), ROOT).rows();
        assertThat(expected).isNotEmpty();
        assertThat(SPLIT.service.execute(Q.of(query), ROOT).rows()).isEqualTo(expected);
        assertThat(TIMESTAMPS.service.execute(Q.of(query), ROOT).rows()).isEqualTo(expected);
    }

    @Test
    void rowPermissionsApplyToEverySegment() {
        String query =
                "{'metrics':['gmv'],'dimensions':['province'],'time':{'range':{'relative':'last_week'}}}";
        Scope alice = DemoModel.supplyAnalyst("alice", "华东");
        var rows = SPLIT.service.execute(Q.of(query), alice).rows();
        assertThat(rows).isEqualTo(WHOLE.service.execute(Q.of(query), alice).rows());
        assertThat(rows).hasSizeLessThan(SPLIT.service.execute(Q.of(query), ROOT).rows().size());
    }

    @Test
    void oneSegmentReadsItsTableAndSeveralAreMergedWithOnlyTheColumnsNeeded() {
        String old =
                compile(
                                "{'metrics':['gmv'],'time':{'range':{'start':'2026-12-01','end':'2026-12-09'}}}")
                        .sql();
        assertThat(old)
                .contains(" FROM fct_trade_di f ")
                .doesNotContain("fct_trade_di_new", "UNION");
        CompiledQuery both =
                compile(
                        "{'metrics':['gmv'],'time':{'range':{'start':'2026-12-08','end':'2026-12-11'}}}");
        assertThat(both.sql())
                .contains(
                        " FROM (SELECT dt AS dt, is_test_account AS is_test_account, pay_amount AS"
                            + " pay_amount FROM fct_trade_di WHERE dt BETWEEN ? AND ? UNION ALL"
                            + " SELECT dt AS dt, is_test_account AS is_test_account, pay_amount AS"
                            + " pay_amount FROM fct_trade_di_new WHERE dt BETWEEN ? AND ?) f ");
        assertThat(both.params())
                .containsSubsequence(
                        LocalDate.of(2026, 12, 8),
                        LocalDate.of(2026, 12, 9),
                        CUTOVER,
                        LocalDate.of(2026, 12, 11),
                        LocalDate.of(2026, 12, 8),
                        LocalDate.of(2026, 12, 11));
        assertThat(both.warnings()).anyMatch(w -> w.contains("2026-12-10 切换") && w.contains("2 段"));
        assertThat(both.warnings()).noneMatch(w -> w.contains("fct_"));
    }

    @Test
    void lineageNamesTheTablesActuallyRead() {
        CompiledQuery one =
                compile("{'metrics':['gmv'],'time':{'range':{'relative':'yesterday'}}}");
        assertThat(one.fieldTraces())
                .allMatch(f -> f.table().equals("fct_trade_di_new（2026-12-10 起）"));
        CompiledQuery both =
                compile(
                        "{'metrics':['gmv'],'dimensions':['area'],'time':{'range':{'relative':'last_week'}}}");
        assertThat(both.fieldTraces())
                .filteredOn(f -> f.joinInfo() == null)
                .isNotEmpty()
                .allMatch(f ->
                        f.table()
                                .equals(
                                        "fct_trade_di（至 2026-12-09）、fct_trade_di_new（2026-12-10"
                                                + " 起）"));
        assertThat(both.fieldTraces())
                .filteredOn(f -> f.joinInfo() != null)
                .allMatch(f -> f.table().equals("dim_region"));
    }

    @Test
    void datesWithoutATableAreRefusedNotUndercounted() {
        UnaryOperator<Dataset> bounded =
                d ->
                        with(
                                d,
                                segment(
                                        "fct_trade_di",
                                        LocalDate.of(2026, 11, 1),
                                        CUTOVER.minusDays(1)),
                                segment("fct_trade_di_new", CUTOVER, LocalDate.of(2026, 12, 31)));
        assertThatThrownBy(() ->
                        compile(
                                bounded,
                                "{'metrics':['gmv'],'time':{'range':{'start':'2026-10-20','end':'2026-11-05'}}}"))
                .isInstanceOf(BiException.class)
                .hasMessageContaining("没有配置 2026-10-20 至 2026-10-31 的底表");
        // 本期都有底表，对比期没有：同样拒绝，不能得出错误的变化率。
        assertThatThrownBy(() ->
                        compile(
                                bounded,
                                "{'metrics':['gmv'],'time':{'range':{'relative':'last_week'},'compare':['yoy']}}"))
                .hasMessageContaining("对比期")
                .hasMessageContaining("2025-12");
        assertThat(
                        compile(
                                        bounded,
                                        "{'metrics':['gmv'],'time':{'range':{'relative':'last_week'}}}")
                                .sql())
                .contains("UNION ALL");
    }

    @Test
    void overlapsAndGapsAreReported() {
        LocalDate d = CUTOVER;
        assertThat(
                        TableFamily.problems(
                                List.of(segment("a", null, d.minusDays(1)), segment("b", d, null))))
                .isEmpty();
        assertThat(TableFamily.problems(List.of(segment("a", null, d), segment("b", d, null))))
                .singleElement()
                .asString()
                .contains("重叠");
        assertThat(TableFamily.problems(List.of(segment("a", null, null), segment("b", d, null))))
                .singleElement()
                .asString()
                .contains("重叠");
        assertThat(
                        TableFamily.problems(
                                List.of(segment("b", d, null), segment("a", null, d.minusDays(3)))))
                .singleElement()
                .asString()
                .contains("2026-12-08 至 2026-12-09");
        assertThat(
                        TableFamily.problems(
                                List.of(segment("a", d, d.minusDays(1)), segment("b", d, d))))
                .singleElement()
                .asString()
                .contains("早于开始日期");
        assertThat(TableFamily.problems(List.of(segment("a", null, null)))).hasSize(1);
    }

    /** 按其他时间字段筛选时读取全部分段，并说明统计范围。 */
    @Test
    void anotherTimeFieldReadsEverySegment() {
        CompiledQuery c =
                compile(
                        d -> {
                            List<DatasetField> fields = new ArrayList<>(d.fields());
                            fields.add(
                                    new DatasetField(
                                            "ship_date",
                                            "f.ship_date",
                                            "DATE",
                                            SemanticType.TIME,
                                            0,
                                            null,
                                            "发货日期"));
                            return with(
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
                                            null,
                                            null,
                                            List.of()),
                                    segment("fct_trade_di", null, CUTOVER.minusDays(1)),
                                    segment("fct_trade_di_new", CUTOVER, null));
                        },
                        "{'metrics':['gmv'],'time':{'field':'ship_date','range':{'relative':'yesterday'}}}");
        assertThat(c.sql())
                .contains("FROM fct_trade_di WHERE dt <= ?")
                .contains("FROM fct_trade_di_new WHERE dt >= ?")
                .contains("f.ship_date BETWEEN ? AND ?");
        assertThat(c.warnings()).anyMatch(w -> w.contains("发货日期") && w.contains("不为空"));
    }

    @ParameterizedTest
    @CsvSource({
        "postgres,\"dt\",\"fct_trade_di_new\"",
        "mysql,`dt`,`fct_trade_di_new`",
        "starrocks,`dt`,`fct_trade_di_new`",
        "clickhouse,\"dt\",\"fct_trade_di_new\"",
        "sqlserver,[dt],[fct_trade_di_new]",
        "oracle,\"DT\",\"FCT_TRADE_DI_NEW\""
    })
    void identifiersAreQuotedForTheDialect(String dialect, String column, String table) {
        SemanticModel m =
                SPLIT.semantics.current().toBuilder()
                        .putDataSource(new DataSource("warehouse", dialect, ""))
                        .build();
        String sql =
                SPLIT.compiler
                        .compile(
                                Q.of(
                                        "{'metrics':['gmv'],'time':{'range':{'relative':'last_week'}}}"),
                                m,
                                ROOT,
                                new SemanticCompiler.Limits(1000, 10000))
                        .sql();
        assertThat(sql)
                .contains(column + " AS dt")
                .contains(" FROM " + table + " WHERE " + column)
                .doesNotContain("SELECT *", "DATE '");
    }

    @Test
    void identifiersAreCheckedAgainBeforeTheyAreWritten() {
        for (Dialect d : Dialect.values()) {
            assertThatThrownBy(() -> d.identifier("t\" WHERE 1=1 --"))
                    .isInstanceOf(IllegalArgumentException.class);
        }
        Dataset ds = SPLIT.semantics.current().dataset("ds_trade").orElseThrow();
        assertThatThrownBy(ds::fromSource).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void valuesAndProfilesReadEverySegment() {
        SemanticModel m = SPLIT.semantics.current();
        Dataset ds = m.dataset("ds_trade").orElseThrow();
        var values = SPLIT.compiler.values(m, ds, "channel", ROOT, List.of(), 10).orElseThrow();
        assertThat(
                        new JdbcTemplate(SPLIT.dataSource)
                                .queryForList(
                                        values.sql(), String.class, values.params().toArray()))
                .isNotEmpty();
        assertThat(values.sql()).contains("fct_trade_di ", "fct_trade_di_new", "UNION ALL");

        DatasetField dt = ds.field("dt").orElseThrow();
        var one = ProfileSql.counts(ds, dt, CUTOVER, 0, List.of(), Dialect.H2);
        assertThat(one.sql()).contains("FROM fct_trade_di_new f").doesNotContain("UNION");
        var several = ProfileSql.counts(ds, dt, CUTOVER, 2, List.of(dt), Dialect.H2);
        var plain =
                ProfileSql.counts(
                        WHOLE.semantics.current().dataset("ds_trade").orElseThrow(),
                        dt,
                        CUTOVER,
                        2,
                        List.of(dt),
                        Dialect.H2);
        assertThat(run(SPLIT, several)).isEqualTo(run(WHOLE, plain));
        assertThat(run(SPLIT, ProfileSql.counts(ds, null, null, 0, List.of(), Dialect.H2)))
                .isEqualTo(
                        run(
                                WHOLE,
                                ProfileSql.counts(
                                        WHOLE.semantics.current().dataset("ds_trade").orElseThrow(),
                                        null,
                                        null,
                                        0,
                                        List.of(),
                                        Dialect.H2)));
        assertThat(CaliberTimeline.baseSource(ds, "f.dt", Dialect.H2).params())
                .containsExactly(CUTOVER.minusDays(1), CUTOVER);
    }

    private static List<Map<String, Object>> run(QueryFixture f, ProfileSql.Statement s) {
        return new JdbcTemplate(f.dataSource).queryForList(s.sql(), s.params().toArray());
    }

    /** 探索式 SQL 直接读取任一段底表时，都要应用数据集的行权限。 */
    @Test
    void theGatewayRestrictsEverySegmentTable() {
        DatasetPolicies none =
                new DatasetPolicies() {
                    @Override
                    public Optional<DatasetPolicy> find(String tenant, String dataset) {
                        return "ds_trade".equals(dataset)
                                ? Optional.of(
                                        new DatasetPolicy(
                                                true,
                                                DatasetPolicy.Unmatched.NONE,
                                                DatasetPolicy.Targets.NOBODY,
                                                List.of(),
                                                List.of()))
                                : Optional.empty();
                    }

                    @Override
                    public long revision(String tenant) {
                        return 1;
                    }
                };
        QueryFixture f = split(none, "DATE");
        Scope alice = DemoModel.supplyAnalyst("alice", "华东");
        for (String table : List.of("fct_trade_di", "fct_trade_di_new")) {
            assertThat(f.gateway.rewrite("select count(*) from " + table, "warehouse", alice))
                    .contains("1 = 0");
        }
    }
}
