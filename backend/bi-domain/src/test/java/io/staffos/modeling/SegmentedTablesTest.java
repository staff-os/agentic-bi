package io.staffos.modeling;

import static io.staffos.modeling.ModelingFixture.ADMIN;
import static io.staffos.modeling.ModelingFixture.SAM;
import static io.staffos.modeling.ModelingFixture.TENANT;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.common.Scope;
import io.staffos.datasource.DataSourceType.Protocol;
import io.staffos.modeling.DatasetSpec.AggSpec;
import io.staffos.modeling.DatasetSpec.Calc;
import io.staffos.modeling.DatasetSpec.FieldSpec;
import io.staffos.modeling.DatasetSpec.JoinSpec;
import io.staffos.modeling.DatasetSpec.MetricSpec;
import io.staffos.modeling.ModelingService.CreateRequest;
import io.staffos.query.protocol.SemanticQuery;
import io.staffos.query.protocol.TimeSpec;
import io.staffos.query.result.QueryResult;
import io.staffos.semantic.model.Enums.Additivity;
import io.staffos.semantic.model.Enums.AggFunction;
import io.staffos.semantic.model.Enums.Polarity;
import io.staffos.semantic.model.Enums.SemanticType;
import io.staffos.semantic.model.TimePartitionBinding;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

/** 分段底表从配置、发布到取数。流量表按 2026-12-01 切换：旧表保留全部日期并故意混入切换后的脏数据，新表只有切换后的日期，因此读错表或重复读取都会使合计不等于原表。 */
class SegmentedTablesTest {
    private static final LocalDate CUT = LocalDate.of(2026, 12, 1);
    private static final String KEY = "traffic_daily";

    private final ModelingFixture fx = new ModelingFixture();
    private JdbcTemplate jdbc;

    @BeforeEach
    void tables() {
        jdbc = new JdbcTemplate(fx.h2);
        jdbc.execute(
                "CREATE TABLE fct_traffic_old AS SELECT * FROM fct_traffic_di WHERE dt < '"
                        + CUT
                        + "'");
        jdbc.execute(
                "INSERT INTO fct_traffic_old SELECT * FROM fct_traffic_di WHERE dt = '"
                        + CUT
                        + "'");
        jdbc.execute(
                "CREATE TABLE fct_traffic_new AS SELECT * FROM fct_traffic_di WHERE dt >= '"
                        + CUT
                        + "'");
        jdbc.execute(
                "CREATE TABLE fct_traffic_slim AS SELECT dt, region_code, channel FROM"
                        + " fct_traffic_di");
        jdbc.execute(
                "CREATE TABLE fct_traffic_text AS SELECT dt, region_code, channel, CAST(page_view"
                    + " AS VARCHAR(20)) AS page_view, visitor_cnt, bounce_cnt, visitor_phone FROM"
                    + " fct_traffic_di");
        fx.dataSources.sync("*", "warehouse");
        jdbc.execute("CREATE TABLE fct_traffic_unsynced AS SELECT * FROM fct_traffic_di");
    }

    @AfterEach
    void close() {
        fx.close();
    }

    private static TimePartitionBinding seg(
            String table, @Nullable LocalDate from, @Nullable LocalDate to) {
        return new TimePartitionBinding(table, from, to, null);
    }

    private static List<TimePartitionBinding> split() {
        return List.of(
                seg("fct_traffic_old", null, CUT.minusDays(1)), seg("fct_traffic_new", CUT, null));
    }

    /** 主表为 {@code base} 的流量数据集，关联地区表，带一个浏览量指标。 */
    private DatasetRecord draft(String base, List<TimePartitionBinding> segments) {
        DatasetRecord r =
                fx.service.create(
                        TENANT,
                        "sam",
                        new CreateRequest(KEY, "流量渠道日汇总", null, "trade", "warehouse", base));
        var s = fx.service.suggestJoin(TENANT, KEY, r.draft(), "dim_region");
        List<FieldSpec> fields = new ArrayList<>(r.draft().fields());
        fields.addAll(s.fields());
        var dims = new ArrayList<>(r.draft().dimensions());
        dims.addAll(s.dimensions());
        DatasetSpec d = r.draft().withModel(List.of(s.join()), fields, dims);
        return fx.service.save(TENANT, "sam", KEY, with(d, segments), r.version());
    }

    private static DatasetSpec with(DatasetSpec d, List<TimePartitionBinding> segments) {
        return new DatasetSpec(
                d.key(),
                d.name(),
                d.description(),
                d.domain(),
                d.dataSource(),
                d.grain(),
                d.freshnessSla(),
                d.base(),
                d.joins(),
                d.timeField(),
                d.fields(),
                d.dimensions(),
                List.of(
                        new MetricSpec(
                                "page_view_total",
                                "浏览量",
                                List.of(),
                                "",
                                new AggSpec(AggFunction.SUM, "page_view"),
                                null,
                                null,
                                List.of(),
                                Additivity.ADDITIVE,
                                "次",
                                "number",
                                Polarity.HIGHER_BETTER,
                                null)),
                segments,
                List.of());
    }

    private void publish(DatasetRecord r) {
        fx.service.publish(TENANT, "sam", KEY, r.version());
    }

    private QueryResult views(Scope scope, LocalDate start, LocalDate end, String... compares) {
        return fx.queries.execute(
                new SemanticQuery(
                        SemanticQuery.VERSION,
                        null,
                        List.of(SemanticQuery.MetricRef.of("page_view_total")),
                        List.of(),
                        List.of(),
                        null,
                        null,
                        new TimeSpec(
                                null,
                                null,
                                TimeSpec.TimeRange.absolute(start, end),
                                List.of(compares),
                                null,
                                null),
                        List.of(),
                        100,
                        null),
                scope);
    }

    private static long total(QueryResult r) {
        return ((Number) r.rows().get(0).get("page_view_total")).longValue();
    }

    private long expected(LocalDate start, LocalDate end, String where) {
        Long n =
                jdbc.queryForObject(
                        "SELECT SUM(t.page_view) FROM fct_traffic_di t JOIN dim_region r"
                                + " ON r.region_code = t.region_code WHERE t.dt BETWEEN ? AND ?"
                                + where,
                        Long.class,
                        start,
                        end);
        return n == null ? 0 : n;
    }

    private List<String> problems(List<TimePartitionBinding> segments) {
        DatasetSpec d = fx.store.find(KEY).orElseThrow().draft();
        return fx.service.validate(TENANT, KEY, with(d, segments)).issues().stream()
                .filter(i -> i.blocking() && i.target().equals(SegmentChecks.TARGET))
                .map(Issue::message)
                .toList();
    }

    @Test
    void publishedSegmentsAreReadByDateAndAddUpAcrossTheSwitch() {
        publish(draft("fct_traffic_new", split()));

        LocalDate a = CUT.minusDays(4);
        LocalDate b = CUT.plusDays(4);
        assertThat(total(views(ADMIN, a, b))).isEqualTo(expected(a, b, ""));
        assertThat(total(views(SAM, a, b))).isEqualTo(expected(a, b, " AND r.area = '华东'"));

        QueryResult before = views(ADMIN, a, CUT.minusDays(1));
        assertThat(total(before)).isEqualTo(expected(a, CUT.minusDays(1), ""));
        assertThat(before.sql())
                .contains("fct_traffic_old")
                .doesNotContain("fct_traffic_new", "UNION");
        QueryResult after = views(ADMIN, CUT, b);
        assertThat(total(after)).isEqualTo(expected(CUT, b, ""));
        assertThat(after.sql())
                .contains("fct_traffic_new")
                .doesNotContain("fct_traffic_old", "UNION");

        // 本期在新表、对比期在旧表。
        QueryResult compared = views(ADMIN, CUT, CUT.plusDays(6), "wow");
        assertThat(compared.sql()).contains("fct_traffic_new", "fct_traffic_old");
        assertThat(compared.rows().get(0).values())
                .anyMatch(v ->
                        v instanceof Number n
                                && n.longValue()
                                        == expected(CUT.minusDays(7), CUT.minusDays(1), ""));
    }

    @Test
    void segmentsSurviveARestartAndCanBeRemovedAgain() {
        publish(draft("fct_traffic_new", split()));
        LocalDate a = CUT.minusDays(4);
        LocalDate b = CUT.plusDays(4);
        fx.restart();
        fx.service.loadPublished();
        assertThat(total(views(ADMIN, a, b))).isEqualTo(expected(a, b, ""));

        DatasetRecord r = fx.store.find(KEY).orElseThrow();
        DatasetRecord saved =
                fx.service.save(TENANT, "sam", KEY, with(r.draft(), List.of()), r.version());
        assertThat(fx.service.validate(TENANT, KEY, null).changes())
                .anyMatch(c -> c.contains("改为只读取 fct_traffic_new"));
        // 未发布的草稿不影响取数。
        assertThat(total(views(ADMIN, a, b))).isEqualTo(expected(a, b, ""));
        publish(saved);
        assertThat(views(ADMIN, a, b).sql()).doesNotContain("fct_traffic_old", "UNION");
        assertThat(total(views(ADMIN, a, b))).isEqualTo(expected(CUT, b, ""));
    }

    @Test
    void datesWithoutATableAreRejectedInsteadOfReturningLess() {
        publish(
                draft(
                        "fct_traffic_new",
                        List.of(
                                seg("fct_traffic_old", CUT.minusDays(10), CUT.minusDays(1)),
                                seg("fct_traffic_new", CUT, null))));
        assertThatThrownBy(() -> views(ADMIN, CUT.minusDays(12), CUT))
                .isInstanceOfSatisfying(
                        BiException.class,
                        e -> assertThat(e.code()).isEqualTo(ErrorCode.INVALID_QUERY))
                .hasMessageContaining("不完整");
        assertThat(total(views(ADMIN, CUT.minusDays(10), CUT)))
                .isEqualTo(expected(CUT.minusDays(10), CUT, ""));
    }

    @Test
    void overlapsGapsAndUnsuitableTablesBlockPublishing() {
        DatasetRecord r = draft("fct_traffic_new", split());
        assertThat(problems(split())).isEmpty();
        assertThat(
                        problems(
                                List.of(
                                        seg("fct_traffic_old", null, CUT),
                                        seg("fct_traffic_new", CUT, null))))
                .anyMatch(m -> m.contains("重叠"));
        assertThat(
                        problems(
                                List.of(
                                        seg("fct_traffic_old", null, CUT.minusDays(3)),
                                        seg("fct_traffic_new", CUT, null))))
                .anyMatch(m -> m.contains("2026-11-29"));
        assertThat(problems(List.of(seg("fct_traffic_new", null, null)))).isNotEmpty();
        assertThat(problems(replacing("fct_traffic_slim")))
                .anyMatch(m -> m.contains("缺少列 page_view"));
        assertThat(problems(replacing("fct_traffic_text"))).anyMatch(m -> m.contains("类型不兼容"));
        assertThat(problems(replacing("fct_traffic_unsynced")))
                .anyMatch(m -> m.contains("不在最近一次同步的元数据中"));
        assertThat(problems(replacing("fct_traffic_old; DROP TABLE dim_region")))
                .anyMatch(m -> m.contains("不支持"));
        assertThat(problems(replacing(""))).containsExactly("请为每一段选择底表");
        assertThat(
                        problems(
                                List.of(
                                        seg("fct_traffic_old", null, CUT.minusDays(1)),
                                        seg("fct_traffic_di", CUT, null))))
                .containsExactly("主表 fct_traffic_new 须是其中一段");

        DatasetRecord saved =
                fx.service.save(
                        TENANT,
                        "sam",
                        KEY,
                        with(r.draft(), replacing("fct_traffic_slim")),
                        r.version());
        assertThatThrownBy(() -> publish(saved)).isInstanceOf(BiException.class);
        assertThat(fx.semantics.current().dataset(KEY)).isEmpty();
        assertThatThrownBy(() -> fx.service.preview(TENANT, KEY, saved.draft(), ADMIN))
                .isInstanceOf(BiException.class);
        assertThatThrownBy(() ->
                        fx.service.collectValues(TENANT, KEY, saved.draft(), "channel", ADMIN))
                .isInstanceOf(BiException.class);
    }

    private static List<TimePartitionBinding> replacing(String table) {
        return List.of(seg(table, null, CUT.minusDays(1)), seg("fct_traffic_new", CUT, null));
    }

    @Test
    void previewValuesAndTrialReadEverySegment() {
        DatasetRecord r = draft("fct_traffic_new", split());
        jdbc.execute(
                "UPDATE fct_traffic_old SET channel = '电话' WHERE dt = '" + CUT.minusDays(1) + "'");
        assertThat(fx.service.collectValues(TENANT, KEY, r.draft(), "channel", ADMIN).values())
                .extracting(v -> v.value())
                .contains("电话", "直播");
        var p = fx.service.preview(TENANT, KEY, r.draft(), SAM);
        int area = p.columns().indexOf("area");
        assertThat(p.rows()).isNotEmpty().allMatch(row -> "华东".equals(row.get(area)));
        assertThat(p.masked()).containsExactly("visitor_phone");
        assertThat(fx.service.trial(TENANT, KEY, r.draft(), "page_view_total", ADMIN).rows())
                .hasSize(7);
    }

    @Test
    void hiddenFieldsCanStillBeReadFromEverySegment() {
        DatasetSpec d = draft("fct_traffic_new", split()).draft();
        jdbc.execute(
                "UPDATE fct_traffic_old SET channel = '电话' WHERE dt = '" + CUT.minusDays(1) + "'");
        DatasetSpec hidden = d.withField(hide(d.field("channel").orElseThrow()));
        assertThat(SpecCompiler.baseColumns(hidden)).doesNotContain("channel");
        assertThat(fx.service.collectValues(TENANT, KEY, hidden, "channel", ADMIN).values())
                .extracting(v -> v.value())
                .contains("电话", "直播");

        // 隐藏的计算字段引用了其他地方没有用到的列。
        FieldSpec calc =
                new FieldSpec(
                        "channel_text",
                        hidden.base().alias(),
                        "",
                        "",
                        SemanticType.DIMENSION,
                        "渠道文本",
                        "",
                        0,
                        true,
                        null,
                        false,
                        Calc.expression("CONCAT([channel], '-')"));
        assertThat(fx.service.calculated().check(TENANT, KEY, hidden, calc, ADMIN).samples())
                .contains("电话-");
        assertThat(
                        fx.service
                                .collectValues(
                                        TENANT, KEY, hidden.withField(calc), "channel_text", ADMIN)
                                .values())
                .extracting(v -> v.value())
                .contains("电话-", "直播-");
    }

    @Test
    void readingAHiddenFieldMissingFromOneSegmentIsRefused() {
        DatasetSpec d = draft("fct_traffic_new", replacing("fct_traffic_slim")).draft();
        DatasetSpec spec =
                d.withFields(
                        d.fields().stream()
                                .map(f -> f.key().equals("visitor_cnt") ? hide(f) : f)
                                .filter(f ->
                                        !List.of("page_view", "bounce_cnt", "visitor_phone")
                                                .contains(f.key()))
                                .toList());
        assertThatThrownBy(() -> fx.service.collectValues(TENANT, KEY, spec, "visitor_cnt", ADMIN))
                .isInstanceOfSatisfying(
                        BiException.class,
                        e ->
                                assertThat(e.details().toString())
                                        .contains("fct_traffic_slim 缺少列 visitor_cnt"));
    }

    private static FieldSpec hide(FieldSpec f) {
        return new FieldSpec(
                f.key(),
                f.alias(),
                f.column(),
                f.dataType(),
                f.role(),
                f.name(),
                f.description(),
                f.sensitivity(),
                true,
                f.dimension(),
                f.suspectedSensitive(),
                f.calc());
    }

    @Test
    void everySegmentIsCheckedAgainstTheLookupTable() {
        draft("fct_traffic_new", split());
        jdbc.execute("UPDATE fct_traffic_old SET region_code = 'ZZ'");
        assertThat(fx.service.validate(TENANT, KEY, null).issues())
                .anyMatch(i ->
                        i.target().startsWith("join:") && i.message().contains("fct_traffic_old"));
    }

    @Test
    void customSqlDatasetsCannotBeSegmented() {
        DatasetSpec d = draft("fct_traffic_new", split()).draft();
        DatasetSpec sql =
                new DatasetSpec(
                        d.key(),
                        d.name(),
                        d.description(),
                        d.domain(),
                        d.dataSource(),
                        d.grain(),
                        d.freshnessSla(),
                        new DatasetSpec.TableRef(
                                "", d.base().alias(), "SELECT * FROM fct_traffic_di"),
                        List.<JoinSpec>of(),
                        d.timeField(),
                        d.fields(),
                        d.dimensions(),
                        d.metrics(),
                        d.segments(),
                        List.of());
        List<Issue> out = new ArrayList<>();
        SegmentChecks.check(
                sql,
                fx.semantics.current(),
                io.staffos.datasource.DataSourceType.H2,
                List.of(),
                out);
        assertThat(out).singleElement().satisfies(i -> assertThat(i.message()).contains("自定义 SQL"));
    }

    @Test
    void typesAreCompatibleOnlyWhenTheyUnionWithoutChangingValues() {
        assertThat(SegmentChecks.compatible("INTEGER", "DECIMAL(18,2)", Protocol.H2)).isTrue();
        assertThat(SegmentChecks.compatible("VARCHAR(8)", "TEXT", Protocol.H2)).isTrue();
        assertThat(SegmentChecks.compatible("DATE", "TIMESTAMP(6)", Protocol.H2)).isFalse();
        assertThat(
                        SegmentChecks.compatible(
                                "TIMESTAMP(6)", "TIMESTAMP(6) WITH TIME ZONE", Protocol.H2))
                .isFalse();
        assertThat(SegmentChecks.compatible("Int32", "Int64", Protocol.CLICKHOUSE)).isFalse();
        assertThat(
                        SegmentChecks.compatible(
                                "Nullable(DateTime64(3))", "DateTime64(3)", Protocol.CLICKHOUSE))
                .isTrue();
        assertThat(SegmentChecks.compatible("NVARCHAR2(20)", "VARCHAR2(20)", Protocol.ORACLE))
                .isFalse();
    }
}
