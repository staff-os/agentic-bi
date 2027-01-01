package io.staffos.agent.nlq;

import static org.assertj.core.api.Assertions.assertThat;

import io.micrometer.observation.ObservationRegistry;
import io.staffos.common.Scope;
import io.staffos.query.QueryLimits;
import io.staffos.query.QueryService;
import io.staffos.query.acl.PermissionEngine;
import io.staffos.query.compile.SemanticCompiler;
import io.staffos.query.demo.DemoModel;
import io.staffos.query.demo.DemoWarehouse;
import io.staffos.query.exec.JdbcQueryExecutor;
import io.staffos.query.protocol.SemanticQuery;
import io.staffos.query.result.ResultCache;
import io.staffos.query.result.ResultStore;
import io.staffos.query.time.TimeResolver;
import io.staffos.semantic.model.Enums.VerifiedQueryStatus;
import io.staffos.semantic.model.FieldFilter;
import io.staffos.semantic.model.MetricCaliber;
import io.staffos.semantic.model.SemanticModel;
import io.staffos.semantic.model.VerifiedQuery;
import io.staffos.semantic.service.InMemorySemanticRepository;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Test;

class IntentCatalogContextTest {
    private static final LocalDate DAY = LocalDate.of(2026, 12, 15);
    private static final SemanticModel MODEL = DemoModel.load(DAY);
    private static final Scope EAST = DemoModel.analyst("reader", "华东");
    private static final Scope ADMIN = DemoModel.admin("owner");
    private static final QueryService QUERIES = warehouse();

    private static QueryService warehouse() {
        var ds = new JdbcDataSource();
        ds.setURL(
                "jdbc:h2:mem:intent_catalog;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1");
        DemoWarehouse.load(ds, DAY);
        var zone = ZoneId.of("Asia/Shanghai");
        var clock = Clock.fixed(DAY.atStartOfDay(zone).toInstant(), zone);
        return new QueryService(
                new InMemorySemanticRepository(MODEL),
                new SemanticCompiler(new PermissionEngine(), new TimeResolver(clock, zone, 1)),
                new JdbcQueryExecutor(Map.of("warehouse", ds)),
                new ResultCache(clock, Duration.ofMinutes(5), 50),
                new ResultStore(50),
                QueryLimits.DEFAULTS,
                ObservationRegistry.NOOP);
    }

    private static String render(SemanticModel model, Scope scope, ContextRecallBridge bridge) {
        return IntentCatalogContext.render(
                "上周各渠道GMV", model, scope, QUERIES, new SemanticQueryContextPacker(), bridge, null);
    }

    @Test
    void staticMembersAndWholeTableProfilesRespectTheEffectiveScope() {
        var profiles =
                new ContextRecallBridge() {
                    @Override
                    public Map<String, String> fallbackNotes(
                            SemanticModel model, Scope scope, Set<String> dimensionKeys) {
                        assertThat(dimensionKeys).doesNotContain("area");
                        return Map.of("channel", "渠道整表画像", "area", "其他来源的画像");
                    }
                };
        assertThat(render(MODEL, EAST, profiles))
                .contains("华东", "channel：渠道")
                .doesNotContain("华北", "华南", "渠道整表画像", "其他来源的画像", "stock_qty");
        assertThat(render(MODEL, ADMIN, profiles))
                .contains("华北", "华南", "渠道整表画像")
                .doesNotContain("其他来源的画像");
    }

    @Test
    void historicalTextAndRawJsonAreNeverForwardedAndExamplesRequirePermission() {
        var example =
                new VerifiedQuery(
                        "sample",
                        "上周各渠道GMV内部复核标记",
                        "sampleHash",
                        """
                        {"version":"semq/v1","metrics":[{"metric":"gmv","alias":"原始别名"}],
                         "dimensions":["channel"],"time":{"range":"last_week"}}
                        """,
                        List.of("gmv"),
                        List.of("channel"),
                        "qa",
                        0,
                        Instant.EPOCH,
                        VerifiedQueryStatus.ACTIVE,
                        ADMIN.tenant());
        var model = MODEL.toBuilder().putVerifiedQuery(example).build();
        assertThat(render(model, EAST, ContextRecallBridge.empty()))
                .doesNotContain("参考已验证问句", "内部复核标记", "原始别名");
        assertThat(render(model, ADMIN, ContextRecallBridge.empty()))
                .contains("参考已验证问句", "指标：[gmv]，分组：[channel]")
                .doesNotContain("内部复核标记", "原始别名");
        var denied =
                new ContextRecallBridge() {
                    @Override
                    public boolean allowsExample(
                            SemanticModel model, Scope scope, SemanticQuery query) {
                        return false;
                    }
                };
        assertThat(render(model, ADMIN, denied)).doesNotContain("参考已验证问句");
    }

    @Test
    void restrictedCalibersDoNotDiscloseTheirPrivatePredicateOrScenario() {
        var restricted = filtered("area", "华南");
        assertThat(render(restricted, EAST, ContextRecallBridge.empty()))
                .contains("内置条件=已应用")
                .doesNotContain("华南", "私有口径说明");
        assertThat(render(restricted, ADMIN, ContextRecallBridge.empty())).contains("大区 eq [华南]");
        assertThat(render(filtered("top_buyer_phone", "私有条件值"), ADMIN, ContextRecallBridge.empty()))
                .doesNotContain("私有条件值", "私有口径说明");
    }

    private static SemanticModel filtered(String key, String value) {
        var c = MODEL.caliber("gmv@v2").orElseThrow();
        var restricted =
                new MetricCaliber(
                        c.id(),
                        c.metric(),
                        c.version(),
                        c.dataset(),
                        c.aggregation(),
                        c.numerator(),
                        c.denominator(),
                        List.of(new FieldFilter(key, "eq", List.of(value))),
                        c.timeField(),
                        c.additivity(),
                        "私有口径说明",
                        c.effectiveFrom(),
                        c.effectiveTo(),
                        c.status(),
                        c.approver(),
                        c.expression(),
                        c.replaces());
        return MODEL.toBuilder().putCaliber(restricted).build();
    }
}
