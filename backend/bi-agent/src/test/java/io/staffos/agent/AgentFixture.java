package io.staffos.agent;

import io.micrometer.observation.ObservationRegistry;
import io.staffos.agent.event.InMemorySessionEventStore;
import io.staffos.agent.nlq.QuestionParser;
import io.staffos.agent.nlq.RuleBasedQuestionParser;
import io.staffos.agent.plan.PlanExecutor;
import io.staffos.agent.tool.DrilldownTool;
import io.staffos.agent.tool.EventMatcher;
import io.staffos.agent.tool.EventRecallTool;
import io.staffos.agent.tool.LayeredDrillTool;
import io.staffos.agent.tool.MetricChangeTool;
import io.staffos.agent.tool.MetricPartsTool;
import io.staffos.agent.tool.SemanticQueryTool;
import io.staffos.agent.tool.SqlExploreTool;
import io.staffos.agent.tool.ToolBox;
import io.staffos.agent.tool.WriteReportTool;
import io.staffos.query.QueryLimits;
import io.staffos.query.QueryService;
import io.staffos.query.acl.PermissionEngine;
import io.staffos.query.compile.SemanticCompiler;
import io.staffos.query.demo.DemoModel;
import io.staffos.query.demo.DemoWarehouse;
import io.staffos.query.exec.JdbcQueryExecutor;
import io.staffos.query.gateway.SqlGateway;
import io.staffos.query.result.FreshnessLookup;
import io.staffos.query.result.QualityLookup;
import io.staffos.query.result.ResultCache;
import io.staffos.query.result.ResultStore;
import io.staffos.query.time.HolidayCalendar;
import io.staffos.query.time.HolidayText;
import io.staffos.query.time.TimeResolver;
import io.staffos.review.ReviewAgent;
import io.staffos.semantic.service.InMemorySemanticRepository;
import io.staffos.skill.BuiltinTools;
import io.staffos.skill.SkillRegistry;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.TreeSet;
import java.util.concurrent.Executors;
import org.h2.jdbcx.JdbcDataSource;
import org.jspecify.annotations.Nullable;

/** The agent wired over the H2 demo warehouse, anchored on 2026-12-15. */
final class AgentFixture {
    static final LocalDate ANCHOR = LocalDate.of(2026, 12, 15);
    final Clock clock =
            Clock.fixed(
                    ANCHOR.atTime(10, 0).toInstant(ZoneOffset.ofHours(8)),
                    ZoneId.of("Asia/Shanghai"));
    final InMemorySemanticRepository semantics =
            new InMemorySemanticRepository(DemoModel.load(ANCHOR));
    final TimeResolver time;
    final QueryService queries;
    final JdbcDataSource warehouse = new JdbcDataSource();
    final PermissionEngine permissions = new PermissionEngine();
    final SkillRegistry skills =
            new SkillRegistry(SkillRegistry.loadClasspath(), new BuiltinTools());
    final InMemorySessionEventStore events = new InMemorySessionEventStore(clock);
    final RuleBasedQuestionParser rules = new RuleBasedQuestionParser(() -> ANCHOR);
    final AgentService agent;

    AgentFixture() {
        this(new RuleBasedQuestionParser(() -> ANCHOR));
    }

    AgentFixture(QuestionParser parser) {
        this(parser, HolidayCalendar.NONE);
    }

    /**
     * @param parser reads questions; null for the rules over this fixture's calendar
     */
    AgentFixture(@Nullable QuestionParser parser, HolidayCalendar holidays) {
        this(parser, holidays, QualityLookup.NONE);
    }

    /** 完整取数和缓存命中均核对质量，测试可在不改变查询路径的情况下统计已交付结果。 */
    AgentFixture(@Nullable QuestionParser parser, HolidayCalendar holidays, QualityLookup quality) {
        this(parser, holidays, quality, () -> {});
    }

    /** 在真实执行器申请数据源时计数，覆盖结果取数和维度成员探测。 */
    AgentFixture(
            @Nullable QuestionParser parser,
            HolidayCalendar holidays,
            QualityLookup quality,
            Runnable beforeSql) {
        time = new TimeResolver(clock, ZoneId.of("Asia/Shanghai"), 1, tenant -> holidays);
        JdbcDataSource ds = warehouse;
        ds.setURL(
                "jdbc:h2:mem:agent"
                        + System.identityHashCode(this)
                        + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH;DB_CLOSE_DELAY=-1");
        DemoWarehouse.load(ds, ANCHOR);
        JdbcQueryExecutor executor =
                new JdbcQueryExecutor(source -> {
                    beforeSql.run();
                    return "warehouse".equals(source) ? Optional.of(ds) : Optional.empty();
                });
        ResultStore store = new ResultStore(500);
        queries =
                new QueryService(
                        semantics,
                        new SemanticCompiler(permissions, time),
                        executor,
                        new ResultCache(clock, Duration.ofMinutes(5), 500),
                        store,
                        QueryLimits.DEFAULTS,
                        ObservationRegistry.NOOP,
                        new QueryService.Metadata(
                                executor::dataVersion, FreshnessLookup.NONE, quality));
        SqlGateway gateway =
                new SqlGateway(semantics, permissions, executor, store, QueryLimits.DEFAULTS);
        ToolBox tools =
                new ToolBox(
                        new BuiltinTools(),
                        List.of(
                                new SemanticQueryTool(queries),
                                new MetricChangeTool(queries, 0.03, 0.002),
                                new DrilldownTool(semantics, queries),
                                new LayeredDrillTool(semantics, queries, 0.03),
                                new MetricPartsTool(semantics, queries),
                                new EventRecallTool(semantics, time, permissions),
                                new WriteReportTool(),
                                new SqlExploreTool(gateway)));
        agent =
                new AgentService(
                        semantics,
                        queries,
                        parser == null ? new RuleBasedQuestionParser(queries) : parser,
                        skills,
                        new PlanExecutor(
                                tools,
                                Executors.newVirtualThreadPerTaskExecutor(),
                                Duration.ofSeconds(30)),
                        new ReviewAgent(),
                        events,
                        new InMemorySessionStore(),
                        clock);
    }

    /** The years' announcements the engine tests use. */
    static HolidayCalendar holidays(int... years) {
        List<HolidayCalendar.Day> days = new ArrayList<>();
        TreeSet<Integer> known = new TreeSet<>();
        for (int year : years) {
            known.add(year);
            try {
                Path file = Path.of("../bi-engine/src/test/resources/holidays/" + year + ".csv");
                days.addAll(HolidayText.parse(year, Files.readString(file)));
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }
        return new HolidayCalendar(known, days);
    }

    /** 切换图谱辅助归因，返回各次计划的统计结果。 */
    java.util.List<AttributionGraph.Outcome> attribution(AttributionGraph.Mode mode) {
        var outcomes = new java.util.concurrent.CopyOnWriteArrayList<AttributionGraph.Outcome>();
        agent.useAttributionGraph(
                new AttributionGraph(
                        mode, new EventMatcher(permissions, time), queries, outcomes::add));
        return outcomes;
    }
}
