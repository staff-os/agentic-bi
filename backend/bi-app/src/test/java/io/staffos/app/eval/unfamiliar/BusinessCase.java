package io.staffos.app.eval.unfamiliar;

import io.micrometer.observation.ObservationRegistry;
import io.staffos.agent.AgentService;
import io.staffos.agent.DatasetChoices;
import io.staffos.agent.DatasetPicker;
import io.staffos.agent.InMemorySessionStore;
import io.staffos.agent.event.InMemorySessionEventStore;
import io.staffos.agent.event.SessionEvent;
import io.staffos.agent.nlq.RuleBasedQuestionParser;
import io.staffos.agent.nlq.Unclear;
import io.staffos.agent.plan.PlanExecutor;
import io.staffos.agent.tool.DrilldownTool;
import io.staffos.agent.tool.EventRecallTool;
import io.staffos.agent.tool.LayeredDrillTool;
import io.staffos.agent.tool.MetricChangeTool;
import io.staffos.agent.tool.MetricPartsTool;
import io.staffos.agent.tool.SemanticQueryTool;
import io.staffos.agent.tool.SqlExploreTool;
import io.staffos.agent.tool.ToolBox;
import io.staffos.agent.tool.WriteReportTool;
import io.staffos.common.Scope;
import io.staffos.datasource.DataSourceService;
import io.staffos.datasource.DataSourceType;
import io.staffos.datasource.TableMeta;
import io.staffos.datasource.crypto.SecretCipher;
import io.staffos.datasource.jdbc.ConnectionPools;
import io.staffos.datasource.jdbc.ConnectionTester;
import io.staffos.datasource.jdbc.HostPolicy;
import io.staffos.modeling.AutoModeler;
import io.staffos.modeling.ModelingService;
import io.staffos.query.QueryLimits;
import io.staffos.query.QueryService;
import io.staffos.query.acl.PermissionEngine;
import io.staffos.query.compile.SemanticCompiler;
import io.staffos.query.exec.JdbcQueryExecutor;
import io.staffos.query.gateway.SqlGateway;
import io.staffos.query.result.QueryResult;
import io.staffos.query.result.ResultCache;
import io.staffos.query.result.ResultStore;
import io.staffos.query.time.TimeResolver;
import io.staffos.review.ReviewAgent;
import io.staffos.semantic.model.Domain;
import io.staffos.semantic.model.SemanticModel;
import io.staffos.semantic.service.InMemorySemanticRepository;
import io.staffos.skill.BuiltinTools;
import io.staffos.skill.SkillRegistry;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Executors;
import org.h2.jdbcx.JdbcDataSource;

/** 一个平台从未见过的业务库。语义层从空开始，只经过连接、同步和一键采用建议，不写任何人工配置。 */
final class BusinessCase implements AutoCloseable {
    static final LocalDate TODAY = LocalDate.of(2026, 12, 15);
    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    private static final String TENANT = "t1";
    private static final String USER = "eva";
    private static final Set<String> REPLIES =
            Set.of("answer", "clarification", "dialogue", "error", "out_of_scope", "plan_proposed");

    private final Scope scope =
            new Scope(TENANT, "w", USER, Set.of(Scope.ADMIN, "sql_explorer"), Map.of(), 3);
    private final JdbcDataSource h2 = new JdbcDataSource();
    private final DataSourceService sources;
    private final InMemorySemanticRepository semantics;
    private final QueryService queries;
    private final ModelingService modeling;
    private final InMemorySessionEventStore events;
    private final AgentService agent;

    /** 最后一轮的回复。{@code result} 仅在返回数据时存在。 */
    record Reply(String type, Map<String, Object> payload, List<Map<String, Object>> rows) {
        boolean answered() {
            return "answer".equals(type);
        }

        QueryResult result() {
            return (QueryResult) payload.get("result");
        }

        String text() {
            Object text = payload.get("question");
            if (text == null) {
                text = payload.get("text");
            }
            return String.valueOf(text == null ? payload.get("message") : text).replace('\n', ' ');
        }
    }

    BusinessCase(String name) {
        this("unfamiliar", name);
    }

    BusinessCase(String folder, String name) {
        this(folder, name, new io.staffos.query.compile.QueryPeriods(Map.of()));
    }

    BusinessCase(String folder, String name, io.staffos.query.compile.QueryPeriods periods) {
        var clock = Clock.fixed(TODAY.atTime(10, 0).toInstant(ZoneOffset.ofHours(8)), ZONE);
        h2.setURL(
                "jdbc:h2:mem:unfamiliar_"
                        + name
                        + System.identityHashCode(this)
                        + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH;DB_CLOSE_DELAY=-1");
        load(folder + "/" + name);
        sources =
                new DataSourceService(
                        new MemoryStores.Sources(),
                        new SecretCipher(Base64.getEncoder().encodeToString(new byte[32])),
                        new ConnectionTester(new HostPolicy(List.of(), true), clock),
                        new ConnectionPools(),
                        key -> List.of(),
                        new DataSourceService.Options(true, 100, 50, Duration.ofSeconds(5)),
                        clock);
        sources.registerBuiltIn(
                new DataSourceService.BuiltIn("biz", "业务库", "", DataSourceType.H2, h2));
        sources.test("*", "biz");
        sources.sync("*", "biz");
        semantics =
                new InMemorySemanticRepository(
                        SemanticModel.builder()
                                .domains(List.of(new Domain("biz", "业务", USER, List.of(), null)))
                                .build());
        var permissions = new PermissionEngine();
        var time = new TimeResolver(clock, ZONE, 1);
        queries =
                new QueryService(
                        semantics,
                        new SemanticCompiler(permissions, time, periods),
                        new JdbcQueryExecutor(sources::pool),
                        new ResultCache(clock, Duration.ofMinutes(5), 200),
                        new ResultStore(500),
                        QueryLimits.DEFAULTS,
                        ObservationRegistry.NOOP);
        modeling =
                new ModelingService(
                        new MemoryStores.Datasets(),
                        sources,
                        semantics,
                        queries,
                        permissions,
                        clock);
        onboard();
        events = new InMemorySessionEventStore(clock);
        var tools = new BuiltinTools();
        agent =
                new AgentService(
                        semantics,
                        queries,
                        new RuleBasedQuestionParser(queries),
                        new SkillRegistry(SkillRegistry.loadClasspath(), tools),
                        new PlanExecutor(
                                new ToolBox(
                                        tools,
                                        List.of(
                                                new SemanticQueryTool(queries),
                                                new MetricChangeTool(queries, 0.03, 0.002),
                                                new DrilldownTool(semantics, queries),
                                                new LayeredDrillTool(semantics, queries, 0.03),
                                                new MetricPartsTool(semantics, queries),
                                                new EventRecallTool(semantics, time, permissions),
                                                new WriteReportTool(),
                                                new SqlExploreTool(
                                                        new SqlGateway(
                                                                semantics,
                                                                permissions,
                                                                new JdbcQueryExecutor(
                                                                        sources::pool),
                                                                new ResultStore(10),
                                                                QueryLimits.DEFAULTS)))),
                                Executors.newVirtualThreadPerTaskExecutor(),
                                Duration.ofSeconds(30)),
                        new ReviewAgent(),
                        events,
                        new InMemorySessionStore(),
                        clock);
    }

    /** 按租户开启组合条件与多语言解析。 */
    void piloting(io.staffos.agent.nlq.MultilingualQueries.Mode mode) {
        agent.multilingual(tenant -> mode);
    }

    /** 开启自动选数据集，并记下每次判断。 */
    void choosing(DatasetChoices.Mode mode, List<DatasetPicker.Decision> seen) {
        agent.choosing(
                new DatasetChoices.Control() {
                    @Override
                    public DatasetChoices.Mode mode(String tenant) {
                        return mode;
                    }

                    @Override
                    public void observe(
                            SessionEvent reply,
                            DatasetChoices.Mode used,
                            DatasetPicker.Decision decision,
                            @org.jspecify.annotations.Nullable String chosen) {
                        seen.add(decision);
                    }
                });
    }

    /** 有业务日期的表各建一个数据集，名称取表注释，全部采用可直接采用的建议后发布。 */
    private void onboard() {
        for (TableMeta t : sources.tables(TENANT, "biz")) {
            if (!"public".equalsIgnoreCase(t.schema())
                    || t.columns().stream()
                            .noneMatch(c ->
                                    c.dataType()
                                            .toUpperCase(Locale.ROOT)
                                            .matches("(DATE|TIMESTAMP).*"))) {
                continue;
            }
            String label = t.remarks() == null || t.remarks().isBlank() ? t.name() : t.remarks();
            var draft =
                    modeling.create(
                            TENANT,
                            USER,
                            new ModelingService.CreateRequest(
                                    t.name(), label, null, "biz", "biz", t.name()));
            var auto = modeling.automatic(scope, draft.key(), draft.draft(), 0);
            var advice = auto.preview(scope, 0);
            List<String> choices = new ArrayList<>();
            if (!advice.grain().isBlank()) {
                choices.add("grain");
            }
            advice.fields().stream()
                    .filter(AutoModeler.BusinessField::rename)
                    .forEach(f -> choices.add("field:" + f.key()));
            advice.relations().stream()
                    .filter(r -> "READY".equals(r.status()))
                    .forEach(r -> choices.add("join:" + r.id()));
            advice.metrics().forEach(m -> choices.add("metric:" + m.key()));
            if (choices.isEmpty()) {
                continue;
            }
            var next =
                    auto.apply(
                            scope,
                            new AutoModeler.Adoption(
                                    0, draft.draft(), advice.signature(), choices));
            var saved = modeling.save(TENANT, USER, draft.key(), next, 0);
            modeling.publish(TENANT, USER, draft.key(), saved.version());
        }
    }

    private void load(String name) {
        try (InputStream in = BusinessCase.class.getResourceAsStream("/" + name + ".sql");
                Connection c = h2.getConnection();
                Statement st = c.createStatement()) {
            st.execute(new String(in.readAllBytes(), StandardCharsets.UTF_8));
        } catch (IOException | SQLException e) {
            throw new IllegalStateException("无法载入业务库 " + name, e);
        }
    }

    /** 依次提问，返回最后一轮的回复。不替用户点选澄清选项。 */
    Reply ask(List<String> turns) {
        return ask(turns, List.of());
    }

    /** 每一轮都限定在这几份数据内。 */
    Reply ask(List<String> turns, List<String> datasets) {
        return conversation(turns, datasets).getLast();
    }

    /** 每轮独立读出实际事件和完整结果，避免把前一轮或最后一轮的答案算到其他轮。 */
    List<Reply> conversation(List<String> turns, List<String> datasets) {
        String id = agent.createSession(scope, "盲测").id();
        List<Reply> observed = new ArrayList<>();
        try {
            long seen = 0;
            for (String turn : turns) {
                agent.ask(id, turn, scope, new AgentService.Ask(false, null, datasets));
                var batch = events.after(id, seen);
                for (var event : batch) {
                    if (event.seq() != ++seen) {
                        throw new IllegalStateException("会话事件不连续");
                    }
                }
                observed.add(readReply(batch));
            }
            return List.copyOf(observed);
        } finally {
            agent.deleteSession(id, scope);
        }
    }

    private Reply readReply(List<SessionEvent> batch) {
        var replies = batch.stream().filter(e -> REPLIES.contains(e.type())).toList();
        if (replies.stream().filter(e -> "answer".equals(e.type())).count() > 1) {
            throw new IllegalStateException("同一轮重复出数");
        }
        var last =
                replies.stream()
                        .filter(e -> "answer".equals(e.type()))
                        .reduce((a, b) -> b)
                        .orElseGet(replies::getLast);
        List<Map<String, Object>> rows = List.of();
        if ("answer".equals(last.type())) {
            var result = (QueryResult) last.payload().get("result");
            // 归因计划的结论没有结果表，不能当作空结果去匹配标准答案。
            rows =
                    result == null
                            ? List.of(Map.<String, Object>of("text", last.payload().get("text")))
                            : queries.result(result.resultId(), scope).rows().stream()
                                    .map(this::codes)
                                    .toList();
        }
        return new Reply(last.type(), last.payload(), rows);
    }

    /** 标准答案查的是原始状态码，结果里显示的是名称，比较前按模型换回原码。 */
    private Map<String, Object> codes(Map<String, Object> row) {
        Map<String, Object> out = new java.util.LinkedHashMap<>(row);
        out.replaceAll((column, value) ->
                model().dimension(column)
                        .flatMap(d ->
                                d.labels().entrySet().stream()
                                        .filter(e -> e.getValue().equals(value))
                                        .<Object>map(Map.Entry::getKey)
                                        .findFirst())
                        .orElse(value));
        return out;
    }

    /** 直接在原始表上执行标准答案，与平台的语义层和编译器无关。 */
    List<List<Object>> gold(String sql) {
        try (Connection c = h2.getConnection();
                Statement st = c.createStatement()) {
            st.execute("set schema gold");
            try (ResultSet rs = st.executeQuery(sql)) {
                List<List<Object>> rows = new ArrayList<>();
                while (rs.next()) {
                    List<Object> row = new ArrayList<>();
                    for (int i = 1; i <= rs.getMetaData().getColumnCount(); i++) {
                        row.add(rs.getObject(i));
                    }
                    rows.add(row);
                }
                return rows;
            }
        } catch (SQLException e) {
            throw new IllegalStateException("标准答案无法执行：" + sql, e);
        }
    }

    /** 单表识别答不了这个问题的原因。 */
    @org.jspecify.annotations.Nullable Unclear unclear(String question, String dataset) {
        return DatasetPicker.why(question, dataset, model(), scope);
    }

    SemanticModel model() {
        return semantics.current();
    }

    @Override
    public void close() {
        sources.close();
    }
}
