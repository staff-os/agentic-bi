package io.staffos.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;

import io.staffos.app.intelligence.OntologyEnrichmentService;
import io.staffos.app.intelligence.OntologyEnrichmentService.AdoptRulesRequest;
import io.staffos.app.intelligence.OntologyEnrichmentService.AdoptRulesResponse;
import io.staffos.app.store.RuleProvenanceStore;
import io.staffos.common.Scope;
import io.staffos.datasource.DataSourceService;
import io.staffos.modeling.DatasetRecord;
import io.staffos.modeling.DatasetSpec;
import io.staffos.modeling.DatasetSpec.FilterSpec;
import io.staffos.modeling.ModelingService;
import io.staffos.query.QueryService;
import io.staffos.query.demo.DemoModel;
import io.staffos.query.protocol.SemanticQuery;
import io.staffos.query.protocol.TimeSpec;
import io.staffos.semantic.model.Enums.Additivity;
import io.staffos.semantic.model.Enums.JoinType;
import java.time.Clock;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;

/** 从生产 SQL 采纳关联、指标和过滤条件。采纳并发布后的取数必须与直接运行原 SQL 相同，不能等价表达的写法必须拒绝。 */
@SpringBootTest
@ActiveProfiles({"dev", "test"})
@TestPropertySource(
        properties = {
            "spring.datasource.url=jdbc:h2:mem:ruleAdoptionTest;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH;DB_CLOSE_DELAY=-1",
            "BI_PGVECTOR_ENABLED=false",
            "BI_NEO4J_URL="
        })
class RuleAdoptionApiTest {
    private static final Scope SAM = DemoModel.steward("sam");
    private static final Scope ADMIN = DemoModel.admin("root");

    @Autowired OntologyEnrichmentService enrichment;
    @Autowired ModelingService modeling;
    @Autowired DataSourceService dataSources;
    @Autowired RuleProvenanceStore provenance;
    @Autowired QueryService queries;
    @Autowired Clock clock;

    @BeforeEach
    void sync() {
        dataSources.sync("*", "warehouse");
    }

    private DatasetRecord create(String key) {
        return modeling.create(
                SAM.tenant(),
                SAM.userId(),
                new ModelingService.CreateRequest(
                        key, "规则采纳 " + key, null, "trade", "warehouse", "fct_traffic_di"));
    }

    private AdoptRulesResponse adopt(DatasetSpec draft, String sql, String... metrics) {
        var rules = extract(draft, sql);
        return enrichment.adoptRules(
                SAM,
                draft.key(),
                new AdoptRulesRequest(
                        draft,
                        sql,
                        "prod",
                        null,
                        rules.joins().stream().map(j -> j.nodeFingerprint()).toList(),
                        List.of(metrics),
                        null,
                        null));
    }

    private io.staffos.datasource.jdbc.ExtractedSqlRules extract(DatasetSpec draft, String sql) {
        return enrichment
                .suggestRules(
                        SAM,
                        draft.key(),
                        new OntologyEnrichmentService.RuleSuggestionRequest(sql, "prod"))
                .rules();
    }

    private void publish(DatasetRecord created, DatasetSpec draft) {
        var saved =
                modeling.save(SAM.tenant(), SAM.userId(), created.key(), draft, created.version());
        assertThat(modeling.validate(SAM.tenant(), created.key(), null).issues())
                .noneMatch(i -> i.blocking());
        modeling.publish(SAM.tenant(), SAM.userId(), created.key(), saved.version());
    }

    private double measured(String metric, LocalDate from, LocalDate to) {
        var result =
                queries.execute(
                        new SemanticQuery(
                                SemanticQuery.VERSION,
                                null,
                                List.of(SemanticQuery.MetricRef.of(metric)),
                                List.of(),
                                List.of(),
                                null,
                                null,
                                new TimeSpec(
                                        null,
                                        null,
                                        TimeSpec.TimeRange.absolute(from, to),
                                        List.of(),
                                        null,
                                        null),
                                List.of(),
                                100,
                                null),
                        ADMIN);
        return ((Number) result.rows().getFirst().get(metric)).doubleValue();
    }

    @Test
    void adoptedMetricsReturnTheSameNumbersAsTheSql() {
        LocalDate to = LocalDate.now(clock).minusDays(1);
        LocalDate from = to.minusDays(6);
        String sql =
                """
                SELECT SUM(f.page_view) AS ra_views,
                       COUNT(*) AS ra_rows,
                       COUNT(DISTINCT f.region_code) AS ra_regions,
                       AVG(f.visitor_cnt) AS ra_avg_visitors,
                       SUM(CASE WHEN f.channel = '直播' THEN f.page_view - f.bounce_cnt ELSE 0 END) AS ra_live,
                       SUM(f.bounce_cnt) * 1.0 / NULLIF(SUM(f.visitor_cnt), 0) AS ra_bounce_rate
                FROM fct_traffic_di f
                LEFT JOIN dim_region r ON f.region_code = r.region_code
                WHERE f.dt BETWEEN '%s' AND '%s'
                  AND f.channel <> '线下'
                  AND r.area IN ('华东', '华南')
                  AND f.page_view > 100
                """
                        .formatted(from, to);
        DatasetRecord created = create("ds_adopt_same");
        String[] keys = {
            "ra_views", "ra_rows", "ra_regions", "ra_avg_visitors", "ra_live", "ra_bounce_rate"
        };
        AdoptRulesResponse adopted = adopt(created.draft(), sql, keys);

        assertThat(adopted.adoptedJoins()).containsExactly("dim_region");
        assertThat(adopted.adoptedMetrics()).containsExactly(keys);
        assertThat(adopted.notes())
                .anyMatch(n -> n.contains("日期范围"))
                .anyMatch(n -> n.contains("期末值"));
        var views = adopted.draft().metric("ra_views").orElseThrow();
        assertThat(views.filters())
                .containsExactly(
                        new FilterSpec("channel", "ne", List.of("线下")),
                        new FilterSpec("area", "in", List.of("华东", "华南")),
                        new FilterSpec("page_view", "gt", List.of("100")));
        assertThat(views.additivity()).isEqualTo(Additivity.ADDITIVE);
        assertThat(adopted.draft().metric("ra_regions").orElseThrow().additivity())
                .isEqualTo(Additivity.NON_ADDITIVE);
        assertThat(adopted.draft().field("ra_live_value").orElseThrow().hidden()).isTrue();

        publish(created, adopted.draft());
        Map<String, Object> direct =
                new JdbcTemplate(dataSources.pool("warehouse").orElseThrow()).queryForMap(sql);
        for (String key : keys) {
            assertThat(measured(key, from, to))
                    .as(key)
                    .isCloseTo(((Number) direct.get(key)).doubleValue(), within(1e-6));
        }

        // 已发布的指标只能走口径评审，不能从 SQL 或过滤条件改写。
        DatasetSpec current = modeling.get(SAM.tenant(), created.key()).draft();
        assertThatThrownBy(() -> adopt(current, sql, "ra_views")).hasMessageContaining("已发布");
        var channel = extract(current, sql).filters().getFirst();
        assertThatThrownBy(() -> addFilter(current, sql, channel.nodeFingerprint(), "ra_views"))
                .hasMessageContaining("评审");
        // 关联、指标的来源 SQL 变化都会提示。
        var drift = enrichment.checkRuleDrift(SAM, created.key(), sql.replace("华南", "华北"));
        assertThat(drift.driftedRules())
                .extracting(d -> d.kind() + " " + d.fieldKey())
                .contains("关联 dim_region", "指标 ra_views");
    }

    private AdoptRulesResponse addFilter(
            DatasetSpec draft, String sql, String fingerprint, String... metrics) {
        return enrichment.adoptRules(
                SAM,
                draft.key(),
                new AdoptRulesRequest(
                        draft,
                        sql,
                        "prod",
                        null,
                        null,
                        null,
                        List.of(fingerprint),
                        List.of(metrics)));
    }

    @Test
    void innerJoinsKeepExcludingUnmatchedRows() {
        DatasetRecord created = create("ds_adopt_inner");
        String join = " FROM fct_traffic_di f JOIN dim_region r ON r.region_code = f.region_code";
        // 没有用到关联表的字段时，平台不会关联它，未匹配的行会被算进来。
        assertThatThrownBy(() ->
                        adopt(
                                created.draft(),
                                "SELECT SUM(f.page_view) AS ri_views" + join,
                                "ri_views"))
                .hasMessageContaining("内连接");
        AdoptRulesResponse used =
                adopt(
                        created.draft(),
                        "SELECT SUM(f.page_view) AS ri_views" + join + " WHERE r.area = '华东'",
                        "ri_views");
        assertThat(used.draft().joins())
                .singleElement()
                .satisfies(j -> assertThat(j.type()).isEqualTo(JoinType.INNER));
        // 再次采纳时关联已存在，不重复添加；指标保留人工设置。
        AdoptRulesResponse again =
                adopt(
                        used.draft(),
                        "SELECT SUM(f.visitor_cnt) AS ri_views" + join + " WHERE r.area = '华东'",
                        "ri_views");
        assertThat(again.adoptedJoins()).isEmpty();
        assertThat(again.draft().joins()).hasSize(1);
        assertThat(again.draft().metric("ri_views").orElseThrow().aggregation().field())
                .isEqualTo("visitor_cnt");
    }

    @Test
    void refusesSqlThatWouldChangeMeaning() {
        DatasetRecord created = create("ds_adopt_refuse");
        record Case(String select, String rest, String reason) {}
        String from = " FROM fct_traffic_di f";
        for (Case c :
                List.of(
                        new Case(
                                "SUM(f.page_view)",
                                from + " WHERE f.channel LIKE '直%'",
                                "不能写进指标口径"),
                        new Case(
                                "SUM(f.page_view)",
                                from + " WHERE f.channel = '直播' OR f.page_view > 10",
                                "不能写进指标口径"),
                        new Case(
                                "SUM(f.page_view)",
                                from + " WHERE f.channel IS NOT NULL",
                                "不能写进指标口径"),
                        new Case("SUM(f.page_view)", from + " WHERE f.dt <> '2026-11-11'", "日期条件"),
                        new Case("SUM(f.page_view)", from + " WHERE f.channel = 1", "类型不同"),
                        new Case("SUM(DISTINCT f.page_view)", from, "DISTINCT"),
                        new Case("SUM(f.page_view / 2)", from, "暂不支持"),
                        new Case("100 * SUM(f.bounce_cnt) / SUM(f.visitor_cnt)", from, "倍数"),
                        new Case("MAX(f.channel)", from, "不是度量"),
                        new Case(
                                "SUM(f.page_view)",
                                from + " HAVING SUM(f.page_view) > 100",
                                "HAVING"),
                        new Case(
                                "COUNT(r.*)",
                                from + " LEFT JOIN dim_region r ON f.region_code = r.region_code",
                                "暂不支持"),
                        new Case(
                                "SUM(t.page_view)",
                                " FROM (SELECT * FROM fct_traffic_di) t",
                                "子查询"),
                        new Case(
                                "SUM(f.page_view)",
                                from + " UNION ALL SELECT SUM(page_view) FROM fct_traffic_his_di",
                                "UNION"),
                        new Case(
                                "SUM(f.page_view)",
                                from + " RIGHT JOIN dim_region r ON f.region_code = r.region_code",
                                "左连接"),
                        new Case(
                                "SUM(f.page_view)",
                                from
                                        + " LEFT JOIN dim_region r ON f.region_code = r.region_code"
                                        + " AND r.area = '华东'",
                                "两列相等"),
                        new Case(
                                "SUM(f.page_view)",
                                from + " LEFT JOIN dim_channel_group g ON f.channel = g.channel",
                                "不唯一"))) {
            assertThatThrownBy(() ->
                            adopt(
                                    created.draft(),
                                    "SELECT " + c.select() + " AS rr_value" + c.rest(),
                                    "rr_value"))
                    .as(c.toString())
                    .hasMessageContaining(c.reason());
        }
        // 没有采纳关联时说明缺少哪张表。
        String joined =
                "SELECT SUM(f.page_view) AS rr_value"
                        + from
                        + " LEFT JOIN dim_region r ON f.region_code = r.region_code";
        assertThatThrownBy(() ->
                        enrichment.adoptRules(
                                SAM,
                                created.key(),
                                new AdoptRulesRequest(
                                        created.draft(),
                                        joined,
                                        null,
                                        null,
                                        null,
                                        List.of("rr_value"),
                                        null,
                                        null)))
                .hasMessageContaining("dim_region");
        // 标识已被目录中的指标使用。
        assertThatThrownBy(() ->
                        adopt(created.draft(), "SELECT SUM(f.page_view) AS gmv" + from, "gmv"))
                .hasMessageContaining("已被占用");
        assertThat(provenance.listByPrefix(SAM.tenant(), "DATASET_METRIC", created.key() + ":"))
                .isEmpty();
    }

    @Test
    void filtersCanBeAddedToDraftMetrics() {
        DatasetRecord created = create("ds_adopt_filter");
        DatasetSpec draft =
                adopt(
                                created.draft(),
                                "SELECT SUM(f.page_view) AS rf_views FROM fct_traffic_di f",
                                "rf_views")
                        .draft();
        String sql =
                "SELECT f.dt FROM fct_traffic_di f WHERE f.visitor_phone IS NULL AND f.bounce_cnt"
                        + " <> -1";
        var filters = extract(draft, sql).filters();
        assertThat(filters).hasSize(2);
        for (var f : filters) {
            var next = addFilter(draft, sql, f.nodeFingerprint(), "rf_views");
            assertThat(next.adoptedFilters()).containsExactly("rf_views:" + f.columnName());
            draft = next.draft();
            // 相同条件不重复添加。
            assertThat(addFilter(draft, sql, f.nodeFingerprint(), "rf_views").adoptedFilters())
                    .isEmpty();
        }
        assertThat(draft.metric("rf_views").orElseThrow().filters())
                .containsExactly(
                        new FilterSpec("visitor_phone", "is_null", List.of()),
                        new FilterSpec("bounce_cnt", "ne", List.of("-1")));
        // 「为空」条件可以编译和执行：演示数据没有空值，因此没有结果。
        publish(created, draft);
        LocalDate to = LocalDate.now(clock).minusDays(1);
        var result =
                queries.execute(
                        new SemanticQuery(
                                SemanticQuery.VERSION,
                                null,
                                List.of(SemanticQuery.MetricRef.of("rf_views")),
                                List.of(),
                                List.of(),
                                null,
                                null,
                                new TimeSpec(
                                        null,
                                        null,
                                        TimeSpec.TimeRange.absolute(to, to),
                                        List.of(),
                                        null,
                                        null),
                                List.of(),
                                100,
                                null),
                        ADMIN);
        assertThat(result.sql()).contains("IS NULL");
        DatasetSpec last = draft;
        assertThatThrownBy(() -> addFilter(last, sql, filters.getFirst().nodeFingerprint()))
                .hasMessageContaining("哪些指标");
    }
}
