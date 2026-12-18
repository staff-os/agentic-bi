package io.aibi.agent;

import io.aibi.agent.event.InMemorySessionEventStore;
import io.aibi.agent.nlq.QuestionParser;
import io.aibi.agent.nlq.RuleBasedQuestionParser;
import io.aibi.agent.plan.PlanExecutor;
import io.aibi.agent.tool.DrilldownTool;
import io.aibi.agent.tool.EventRecallTool;
import io.aibi.agent.tool.MetricChangeTool;
import io.aibi.agent.tool.SemanticQueryTool;
import io.aibi.agent.tool.SqlExploreTool;
import io.aibi.agent.tool.ToolBox;
import io.aibi.agent.tool.WriteReportTool;
import io.aibi.query.QueryLimits;
import io.aibi.query.QueryService;
import io.aibi.query.acl.PermissionEngine;
import io.aibi.query.compile.SemanticCompiler;
import io.aibi.query.demo.DemoModel;
import io.aibi.query.demo.DemoWarehouse;
import io.aibi.query.exec.JdbcQueryExecutor;
import io.aibi.query.gateway.SqlGateway;
import io.aibi.query.result.ResultCache;
import io.aibi.query.result.ResultStore;
import io.aibi.query.time.TimeResolver;
import io.aibi.review.ReviewAgent;
import io.aibi.semantic.service.InMemorySemanticRepository;
import io.aibi.skill.BuiltinTools;
import io.aibi.skill.SkillRegistry;
import io.micrometer.observation.ObservationRegistry;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import org.h2.jdbcx.JdbcDataSource;

/** The agent wired over the H2 demo warehouse, anchored on 2026-12-15. */
final class AgentFixture {
  static final LocalDate ANCHOR = LocalDate.of(2026, 12, 15);
  final Clock clock =
      Clock.fixed(
          ANCHOR.atTime(10, 0).toInstant(ZoneOffset.ofHours(8)), ZoneId.of("Asia/Shanghai"));
  final InMemorySemanticRepository semantics =
      new InMemorySemanticRepository(DemoModel.load(ANCHOR));
  final TimeResolver time = new TimeResolver(clock, ZoneId.of("Asia/Shanghai"), 1);
  final QueryService queries;
  final SkillRegistry skills = new SkillRegistry(SkillRegistry.loadClasspath(), new BuiltinTools());
  final InMemorySessionEventStore events = new InMemorySessionEventStore(clock);
  final RuleBasedQuestionParser rules = new RuleBasedQuestionParser();
  final AgentService agent;

  AgentFixture() {
    this(new RuleBasedQuestionParser());
  }

  AgentFixture(QuestionParser parser) {
    JdbcDataSource ds = new JdbcDataSource();
    ds.setURL(
        "jdbc:h2:mem:agent"
            + System.identityHashCode(this)
            + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH;DB_CLOSE_DELAY=-1");
    DemoWarehouse.load(ds, ANCHOR);
    PermissionEngine permissions = new PermissionEngine();
    JdbcQueryExecutor executor = new JdbcQueryExecutor(Map.of("warehouse", ds));
    ResultStore store = new ResultStore(500);
    queries =
        new QueryService(
            semantics,
            new SemanticCompiler(permissions, time),
            executor,
            new ResultCache(clock, Duration.ofMinutes(5), 500),
            store,
            QueryLimits.DEFAULTS,
            ObservationRegistry.NOOP);
    SqlGateway gateway =
        new SqlGateway(semantics, permissions, executor, store, QueryLimits.DEFAULTS);
    ToolBox tools =
        new ToolBox(
            new BuiltinTools(),
            List.of(
                new SemanticQueryTool(queries),
                new MetricChangeTool(queries, 0.03, 0.002),
                new DrilldownTool(queries),
                new EventRecallTool(semantics, time),
                new WriteReportTool(),
                new SqlExploreTool(gateway)));
    agent =
        new AgentService(
            semantics,
            queries,
            parser,
            skills,
            new PlanExecutor(
                tools, Executors.newVirtualThreadPerTaskExecutor(), Duration.ofSeconds(30)),
            new ReviewAgent(),
            events,
            new InMemorySessionStore(),
            clock);
  }
}
