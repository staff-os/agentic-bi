package io.staffos.app.eval;

import static org.assertj.core.api.Assertions.assertThat;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.staffos.agent.AgentService;
import io.staffos.agent.SessionStore;
import io.staffos.agent.event.SessionEvent;
import io.staffos.agent.event.SessionEventStore;
import io.staffos.agent.nlq.ParseOutcome;
import io.staffos.agent.nlq.QuestionParser;
import io.staffos.agent.plan.PlanExecutor;
import io.staffos.app.config.DataSourceProperties;
import io.staffos.app.config.EvaluationParsers;
import io.staffos.app.config.GraphAssistSettings;
import io.staffos.app.config.HintSettings;
import io.staffos.app.config.ModelCatalog;
import io.staffos.app.config.VectorHintSettings;
import io.staffos.app.intelligence.Discovery;
import io.staffos.app.intelligence.EmbeddingSettings;
import io.staffos.app.intelligence.GraphAssist;
import io.staffos.app.intelligence.GraphIndex;
import io.staffos.app.intelligence.HintGovernance;
import io.staffos.app.intelligence.HintRuntime;
import io.staffos.app.intelligence.HintStore;
import io.staffos.app.intelligence.LearningService;
import io.staffos.app.intelligence.SemanticHintIndex;
import io.staffos.app.intelligence.VectorIndex;
import io.staffos.app.store.HolidayCalendars;
import io.staffos.common.Hashing;
import io.staffos.common.Scope;
import io.staffos.query.QueryService;
import io.staffos.query.demo.DemoModel;
import io.staffos.query.time.TimeResolver;
import io.staffos.review.ReviewAgent;
import io.staffos.semantic.model.Dimension;
import io.staffos.semantic.model.Hint;
import io.staffos.semantic.model.SemanticModel;
import io.staffos.semantic.service.InMemorySemanticRepository;
import io.staffos.semantic.service.SemanticRepository;
import io.staffos.skill.SkillRegistry;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.function.Function;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Asks every question of the evaluation set through the same service as the chat and scores the
 * replies. The rule engine is the gate: a question it used to get right must stay right. A model is
 * only measured, because its answers may vary. The report goes to {@code target/question-eval}.
 */
@SpringBootTest
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@ActiveProfiles({"dev", "test"})
@TestPropertySource(
        properties = {
            "spring.datasource.url=jdbc:h2:mem:questionEval;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH",
            "bi.hints.mode=SHADOW",
            "BI_PGVECTOR_ENABLED=false",
            "BI_NEO4J_URL="
        })
class QuestionEvaluationTest {
    /** Events that end a turn with something to show. */
    private static final Set<String> REPLIES =
            Set.of("answer", "dialogue", "clarification", "error", "out_of_scope", "plan_proposed");

    @Autowired AgentService agent;
    @Autowired SessionEventStore events;
    @Autowired SemanticRepository semantics;
    @Autowired QueryService queries;
    @Autowired QuestionParser parser;
    @Autowired SkillRegistry skills;
    @Autowired PlanExecutor executor;
    @Autowired SessionStore sessions;
    @Autowired TimeResolver time;
    @Autowired Clock clock;
    @Autowired JsonMapper json;
    @Autowired ModelCatalog catalog;
    @Autowired VectorIndex vectors;
    @Autowired HintSettings settings;
    @Autowired VectorHintSettings vectorSettings;
    @Autowired JdbcTemplate jdbc;
    @Autowired DataSourceProperties dataProperties;
    @Autowired LearningService learning;
    @Autowired HintGovernance governance;
    @Autowired HintStore hintStore;
    @Autowired HintRuntime runtime;
    @Autowired HolidayCalendars holidays;

    /** 固定同一批业务题，只改变租户已发布词义，逐题核对两轮学习没有损伤既有能力。 */
    @Test
    void learningKeepsPriorQuestions() throws Exception {
        var registry = new SimpleMeterRegistry();
        try {
            var active =
                    new Discovery(
                            semantics,
                            vectors,
                            new GraphIndex("", "", ""),
                            new HintSettings(HintSettings.Mode.ACTIVE, settings.entries()),
                            queries,
                            registry,
                            null,
                            hintStore);
            var selected = EvaluationParsers.rules(catalog, queries, active);
            var service =
                    new AgentService(
                            semantics,
                            queries,
                            selected,
                            skills,
                            executor,
                            new ReviewAgent(),
                            events,
                            sessions,
                            clock);
            var baseline = run("rules", "学习前", service, selected, "learning-base");
            var sam = DemoModel.steward("sam");
            var ada = DemoModel.admin("ada");
            for (String phrase : List.of("仓底数", "销退金")) {
                String target = phrase.equals("仓底数") ? "stock_qty" : "refund_amount";
                for (String day : List.of("上周", "昨天")) {
                    var user = DemoModel.steward("train-" + day);
                    String id = service.createSession(user, "构建样本").id();
                    service.ask(
                            id,
                            day + phrase,
                            user,
                            new AgentService.Ask(false, null, List.of(), "rules"));
                    var event = reply(id);
                    assertThat(event.type()).isEqualTo("clarification");
                    if (day.equals("上周")) {
                        learning.correct(
                                user,
                                id,
                                event.seq(),
                                new LearningService.CorrectionInput(phrase, target, true));
                    }
                }
                long version = governance.workspace(sam).version();
                var gap =
                        learning.gaps(sam).items().stream()
                                .filter(x -> x.phrase().equals(phrase))
                                .findFirst()
                                .orElseThrow();
                var p = learning.accept(sam, gap.id(), new LearningService.AcceptGap(version));
                var trial = governance.evaluate(sam, p.id(), p.generation());
                assertThat(trial.passed()).isTrue();
                governance.review(
                        ada,
                        p.id(),
                        new HintGovernance.HintReviewRequest(
                                p.generation() + 1, trial.id(), "业务题回归", false),
                        true);
                var rows =
                        run(
                                "rules",
                                "第 " + (version + 1) + " 轮",
                                service,
                                selected,
                                "learning-v" + (version + 1));
                assertThat(rows).hasSameSizeAs(baseline);
                for (int i = 0; i < rows.size(); i++) {
                    assertThat(rows.get(i).q().id()).isEqualTo(baseline.get(i).q().id());
                    assertThat(rows.get(i).correct()).as(rows.get(i).q().id()).isTrue();
                    assertThat(rows.get(i).type()).isEqualTo(baseline.get(i).type());
                }
            }
        } finally {
            registry.close();
        }
    }

    /** One scored question. */
    private record Row(
            Question q,
            Scope scope,
            String type,
            JsonNode payload,
            Scorer.Verdict verdict,
            boolean top3,
            long ms) {
        boolean correct() {
            return verdict.outcome() == Scorer.Outcome.CORRECT;
        }
    }

    @Test
    void rulesKeepWhatTheyGetRight() throws Exception {
        List<Row> rows = run("rules", "规则引擎");
        // 在计时、评分与会话清理结束后记录逐题对照，不复制原问、取值和业务行。
        var signatures = new StringBuilder();
        for (var row : rows) {
            signatures
                    .append(row.q().id())
                    .append('\t')
                    .append(row.type())
                    .append('\t')
                    .append(row.verdict().outcome())
                    .append('\t')
                    .append(Hashing.sha256(row.payload().path("query").toString()))
                    .append('\n');
        }
        Files.writeString(Path.of("target", "question-eval", "rules.tsv"), signatures);
        if (Boolean.getBoolean("bi.eval.nlu")) {
            var audit = new NluAudit();
            for (var row : rows) {
                var scope = row.scope();
                audit.inspect(
                        row.q(), row.type(), row.payload(), semantics.current(scope), scope, time);
            }
            audit.write();
        }
        assertThat(rows).hasSizeGreaterThanOrEqualTo(100);
        assertThat(rows.stream().map(r -> r.q().id())).doesNotHaveDuplicates();
        assertThat(rows.stream().filter(r -> !r.correct() && r.q().known() == null))
                .as("答错或反应不对的题目")
                .extracting(r -> r.q().id() + " " + r.q().q() + "：" + r.verdict().why())
                .isEmpty();
        assertThat(rows.stream().filter(r -> r.correct() && r.q().known() != null))
                .as("已经修好的题目，请删掉题集里的 known")
                .extracting(r -> r.q().id())
                .isEmpty();
    }

    /** 在同一个应用里在线切换并回退，逐题核对后台开关真正影响的问数结果。 */
    @Test
    void tenantModeChangesTheLiveParser() throws Exception {
        var admin = DemoModel.admin("eval-admin");
        var before = governance.workspace(admin).runtime().setting();
        assertThat(before.mode()).isEqualTo(HintSettings.Mode.SHADOW);
        var enabled =
                runtime.update(
                        admin, new HintRuntime.Change(before.revision(), HintSettings.Mode.ACTIVE));
        try {
            List<Row> rows = run("rules", "租户在线启用", agent, parser, "tenant-active");
            assertThat(rows).hasSizeGreaterThanOrEqualTo(307);
            assertThat(rows.stream().filter(row -> !row.correct()).map(row -> row.q().id()))
                    .isEmpty();
        } finally {
            runtime.rollback(admin, enabled.revision());
        }
        var restored = run("rules", "回退到影子模式", agent, parser, "tenant-restored");
        assertThat(restored.stream().filter(row -> !row.correct()).map(row -> row.q().id()))
                .containsExactlyElementsOf(
                        restored.stream()
                                .filter(row -> row.q().known() != null)
                                .map(row -> row.q().id())
                                .toList());
        assertThat(restored)
                .noneMatch(row -> row.verdict().outcome() == Scorer.Outcome.WRONG_ANSWER);
    }

    /** Measures the deployment model; set BI_PLATFORM_LLM_ENABLED and the BI_LLM_* variables too. */
    @Test
    @EnabledIfEnvironmentVariable(named = "BI_EVAL_MODEL", matches = "true")
    void measuresTheDeploymentModel() throws Exception {
        assertThat(run("environment", "部署模型")).isNotEmpty();
    }

    private List<Row> run(String modelId, String name) throws Exception {
        return run(modelId, name, agent, parser, modelId);
    }

    private List<Row> run(
            String modelId,
            String name,
            AgentService service,
            QuestionParser selected,
            String reportId)
            throws Exception {
        assertThat(time.today()).as("题集按这一天标注").isEqualTo(LocalDate.of(2026, 12, 15));
        AgentService sameName = withSharedNames(selected);
        Scorer scorer = new Scorer(time);
        int workers = modelId.equals("rules") ? localWorkers() : 1;
        List<Row> rows =
                evaluate(
                        Question.load(),
                        workers,
                        q ->
                                ask(
                                        q,
                                        "same_name".equals(q.model()) ? sameName : service,
                                        modelId,
                                        scorer));
        report(reportId, name, rows, workers);
        var model = semantics.current();
        List<EvaluationDiagnosis.QuestionDiagnosis> diagnoses =
                rows.stream()
                        .map(r ->
                                EvaluationDiagnosis.diagnose(
                                        r.q(), r.type(), r.payload(), r.verdict(), model))
                        .toList();
        String configDigest =
                Hashing.sha256(json.writeValueAsString(settings.entries())).substring(0, 16);
        var snapshot =
                EvaluationDiagnosis.summarize(
                        reportId,
                        "v" + model.version(),
                        "v" + governance.workspace(DemoModel.steward("eval-steward")).version(),
                        configDigest,
                        diagnoses);
        EvaluationDiagnosis.writeReports(snapshot, json);
        return rows;
    }

    // 外部向量服务保持原有请求节奏，规则题最多同时占用四个会话。
    private static int localWorkers() {
        return System.getenv("BI_EVAL_BGE_PORT") == null
                ? Math.clamp(Integer.getInteger("bi.eval.workers", 4), 1, 4)
                : 1;
    }

    /** 题内追问和点选顺序不变。等待整轮结束并按题库顺序取回，之后才能切换租户配置。 */
    private static <T, R> List<R> evaluate(List<T> cases, int workers, Function<T, R> run)
            throws Exception {
        if (workers == 1) {
            return cases.stream().map(run).toList();
        }
        var tasks = cases.stream().<Callable<R>>map(item -> () -> run.apply(item)).toList();
        List<R> results = new ArrayList<>(cases.size());
        try (var pool = Executors.newFixedThreadPool(workers)) {
            for (var result : pool.invokeAll(tasks)) {
                results.add(result.get());
            }
        }
        return results;
    }

    private Row ask(Question q, AgentService service, String modelId, Scorer scorer) {
        Scope scope =
                switch (q.as() == null ? "steward" : q.as()) {
                    case "steward" -> DemoModel.steward("eval-steward");
                    case "east" -> DemoModel.analyst("eval-east", "华东");
                    case "guest" -> DemoModel.guest("eval-guest");
                    case "calendar" -> withHolidays();
                    default -> throw new IllegalArgumentException("Unknown user " + q.as());
                };
        var how = new AgentService.Ask(false, null, Question.orEmpty(q.limit()), modelId);
        String session = service.createSession(scope, q.id()).id();
        for (String before : Question.orEmpty(q.after())) {
            service.ask(session, before, scope, how);
            assertThat(reply(session).type())
                    .as(q.id() + " 的上文「" + before + "」")
                    .isEqualTo("answer");
        }
        long start = System.nanoTime();
        service.ask(session, q.q(), scope, how);
        long ms = (System.nanoTime() - start) / 1_000_000;
        SessionEvent last = reply(session);
        // 评分前清理独立测试会话，级联移除澄清信号，避免保留题进入学习证据。
        service.deleteSession(session, scope);
        JsonNode payload = json.valueToTree(last.payload());
        Question.Ask ask = q.ask();
        return new Row(
                q,
                scope,
                last.type(),
                payload,
                scorer.score(q, last.type(), payload),
                ask != null && ask.first() != null && Scorer.offers(ask, payload),
                ms);
    }

    /** A steward of another tenant, whose administrator has imported 2025 and 2026. */
    private synchronized Scope withHolidays() {
        Scope s = DemoModel.steward("eval-calendar");
        Scope other =
                new Scope(
                        "t-calendar",
                        s.workspace(),
                        s.userId(),
                        s.roles(),
                        s.attributes(),
                        s.clearance());
        if (holidays.years(other.tenant()).isEmpty()) {
            Scope admin =
                    new Scope(
                            "t-calendar", s.workspace(), "root", Set.of(Scope.ADMIN), Map.of(), 3);
            for (int year : List.of(2025, 2026)) {
                try {
                    Path file =
                            Path.of("../bi-engine/src/test/resources/holidays/" + year + ".csv");
                    holidays.save(admin, year, Files.readString(file));
                } catch (IOException e) {
                    throw new UncheckedIOException(e);
                }
            }
        }
        return other;
    }

    /** The first thing shown after the latest message. */
    private SessionEvent reply(String session) {
        SessionEvent shown = null;
        for (SessionEvent e : events.after(session, 0)) {
            if (e.type().equals("user_message")) {
                shown = null;
            } else if (shown == null && REPLIES.contains(e.type())) {
                shown = e;
            }
        }
        return Objects.requireNonNull(shown, "no reply");
    }

    /** The demo model where 类型 means channel or category, and 归属 means channel or province. */
    private AgentService withSharedNames(QuestionParser selected) {
        SemanticModel base = semantics.current();
        SemanticModel shared =
                base.toBuilder()
                        .putDimension(also(base, "channel", "类型", "归属"))
                        .putDimension(also(base, "category", "类型"))
                        .putDimension(also(base, "province", "归属"))
                        .build();
        return new AgentService(
                new InMemorySemanticRepository(shared),
                queries,
                selected,
                skills,
                executor,
                new ReviewAgent(),
                events,
                sessions,
                clock);
    }

    private static Dimension also(SemanticModel model, String key, String... synonyms) {
        Dimension d = model.dimension(key).orElseThrow();
        List<String> all = new ArrayList<>(d.synonyms());
        all.addAll(List.of(synonyms));
        return new Dimension(key, d.name(), all, d.domain(), d.type(), d.parent(), d.values());
    }

    @Test
    void shadowOnlyCountsAndActiveSkipsContext() {
        var graph = new GraphIndex("", "", "");
        var meters = new SimpleMeterRegistry();
        try {
            var off =
                    new Discovery(
                            semantics,
                            vectors,
                            graph,
                            new HintSettings(HintSettings.Mode.OFF, settings.entries()),
                            queries,
                            meters);
            var shadow = new Discovery(semantics, vectors, graph, settings, queries, meters);
            var active =
                    new Discovery(
                            semantics,
                            vectors,
                            graph,
                            new HintSettings(HintSettings.Mode.ACTIVE, settings.entries()),
                            queries,
                            meters);
            var user = DemoModel.steward("eval-shadow");
            var model = semantics.current();
            String q = "上周退货情况";
            var c = new ParseOutcome.Clarify("选择指标", "append", q, List.of());
            var base = off.suggest(c, q, model, user, false);
            assertThat(shadow.suggest(c, q, model, user, false)).isEqualTo(base);
            assertThat(active.suggest(c, q, model, user, false, false)).isEqualTo(base);
            assertThat(
                            meters.get("bi.hints.decisions")
                                    .tag("mode", "SHADOW")
                                    .tag("changed", "true")
                                    .counter()
                                    .count())
                    .isEqualTo(1);
            assertThat(meters.getMeters()).hasSize(1);
            assertThat(active.suggest(c, q, model, user, false)).isNotEqualTo(base);
            assertThat(active.suggest(c, q, model, DemoModel.guest("eval-guest"), false))
                    .isEqualTo(off.suggest(c, q, model, DemoModel.guest("eval-guest"), false));
        } finally {
            meters.close();
        }
    }

    /** 真实模型评测只接收本机端口，不读取任何供应商密钥或部署地址。 */
    @Test
    @EnabledIfEnvironmentVariable(named = "BI_EVAL_BGE_PORT", matches = "[0-9]{4,5}")
    void compareSemanticHints() throws Exception {
        var fresh = HintCases.dense();
        var groups =
                java.util.stream.Stream.concat(HintCases.load().stream(), fresh.stream()).toList();
        var examples =
                vectorSettings.profiles().stream()
                        .flatMap(p ->
                                java.util.stream.Stream.concat(
                                        p.positive().stream(), p.negative().stream()))
                        .toList();
        var phrases = settings.entries().stream().flatMap(h -> h.phrases().stream()).toList();
        assertThat(fresh).allMatch(g -> phrases.stream().noneMatch(g.positive()::contains));
        assertThat(groups)
                .noneMatch(g -> examples.contains(g.positive()) || examples.contains(g.negative()));
        var url = "http://127.0.0.1:" + System.getenv("BI_EVAL_BGE_PORT") + "/v1/embeddings";
        var embeddings = new EmbeddingSettings(jdbc, dataProperties, url, "bge-small-zh-v1.5", "");
        assertThat(embeddings.get(DemoModel.admin("eval")).source()).isEqualTo("deployment");
        var local = new VectorIndex(jdbc, false, embeddings);
        var config =
                new VectorHintSettings(
                        true,
                        vectorSettings.minimum(),
                        vectorSettings.margin(),
                        vectorSettings.profiles());
        var index = new SemanticHintIndex(embeddings, config);
        var meters = new SimpleMeterRegistry();
        try {
            var graph = new GraphIndex("", "", "");
            var active = new HintSettings(HintSettings.Mode.ACTIVE, settings.entries());
            // 固定规则解析输出，后两组仅在缺指标时模拟允许向量的模型回退分支。
            var variants =
                    List.of(
                            new Discovery(semantics, local, graph, active, queries, meters),
                            denseDiscovery(local, graph, active, meters, null),
                            denseDiscovery(local, graph, active, meters, index));
            var parsers =
                    variants.stream()
                            .map(d -> EvaluationParsers.rules(catalog, queries, d))
                            .toList();
            var services =
                    parsers.stream()
                            .map(p ->
                                    new AgentService(
                                            semantics,
                                            queries,
                                            p,
                                            skills,
                                            executor,
                                            new ReviewAgent(),
                                            events,
                                            sessions,
                                            clock))
                            .toList();
            var rows = new ArrayList<DenseReport.Row>();
            for (var group : groups) {
                var results = new HintCases.Score[3];
                for (int j = 0; j < 3; j++) {
                    int i = (j + rows.size()) % 3;
                    results[i] = exercise(group, services.get(i));
                }
                rows.add(new DenseReport.Row(group, results[0], results[1], results[2]));
            }
            var hits =
                    meters.find("bi.hints.decisions").tag("status", "VECTOR").counters().stream()
                            .mapToDouble(c -> c.count())
                            .sum();
            DenseReport.write(rows, Hashing.sha256(json.writeValueAsString(config)), (int) hits);
            var reportIds = List.of("composed-control", "embedding-control", "hybrid");
            for (int i = 0; i < 3; i++) {
                var old =
                        run(
                                "rules",
                                reportIds.get(i),
                                services.get(i),
                                parsers.get(i),
                                reportIds.get(i));
                assertThat(old).filteredOn(r -> !r.correct()).extracting(r -> r.q().id()).isEmpty();
            }
            assertThat(hits).isPositive();
            assertThat(meters.find("bi.hints.vector.failures").counters()).isEmpty();
            assertThat(meters.find("bi.hints.failures").counters()).isEmpty();
            assertThat(rows)
                    .filteredOn(r ->
                            r.hybrid().wrong() && !r.composed().wrong()
                                    || !r.hybrid().passed() && r.composed().passed())
                    .extracting(r -> r.group().id())
                    .isEmpty();
            var set = rows.stream().filter(r -> r.group().id().startsWith("dense")).toList();
            assertThat(set.stream().filter(r -> r.hybrid().passed()).count())
                    .isGreaterThan(set.stream().filter(r -> r.composed().passed()).count())
                    .isGreaterThan(set.stream().filter(r -> r.embedding().passed()).count());
        } finally {
            meters.close();
        }
    }

    private Discovery denseDiscovery(
            VectorIndex local,
            GraphIndex graph,
            HintSettings active,
            SimpleMeterRegistry meters,
            @org.jspecify.annotations.Nullable SemanticHintIndex index) {
        return new Discovery(semantics, local, graph, active, queries, meters, index) {
            @Override
            public ParseOutcome suggest(
                    ParseOutcome result,
                    String question,
                    SemanticModel model,
                    Scope scope,
                    boolean remote,
                    boolean fresh) {
                return super.suggest(result, question, model, scope, true, fresh);
            }
        };
    }

    @Test
    void compareHints() throws Exception {
        var groups = HintCases.load();
        assertThat(settings.entries()).isNotEmpty();
        var graph = new GraphIndex("", "", "");
        var meters = new SimpleMeterRegistry();
        try {
            var base = new Discovery(semantics, vectors, graph);
            var dictionary = EvaluationParsers.dictionary(semantics, vectors, graph, settings);
            var active =
                    new Discovery(
                            semantics,
                            vectors,
                            graph,
                            new HintSettings(HintSettings.Mode.ACTIVE, settings.entries()),
                            queries,
                            meters);
            // 使用同一份词表，移除可组合主题以复现上一版。新题不得包含词表中的完整短语。
            var prior =
                    settings.entries().stream()
                            .map(h ->
                                    new Hint(
                                            h.tenant(),
                                            h.domain(),
                                            h.metric(),
                                            h.measure(),
                                            h.phrases(),
                                            h.evidence(),
                                            null))
                            .toList();
            var literal =
                    new Discovery(
                            semantics,
                            vectors,
                            graph,
                            new HintSettings(HintSettings.Mode.ACTIVE, prior),
                            queries,
                            meters);
            var phrases = prior.stream().flatMap(h -> h.phrases().stream()).toList();
            var unseen =
                    groups.stream()
                            .filter(g ->
                                    g.transferOov()
                                            || g.id().startsWith("novel")
                                            || g.id().startsWith("holdout"))
                            .toList();
            assertThat(unseen)
                    .hasSize(55)
                    .allMatch(g ->
                            phrases.stream().noneMatch(Hint.normalize(g.positive())::contains));
            var variants = List.of(base, dictionary, literal, active);
            var parsers =
                    variants.stream()
                            .map(d -> EvaluationParsers.rules(catalog, queries, d))
                            .toList();
            var services =
                    parsers.stream()
                            .map(p ->
                                    new AgentService(
                                            semantics,
                                            queries,
                                            p,
                                            skills,
                                            executor,
                                            new ReviewAgent(),
                                            events,
                                            sessions,
                                            clock))
                            .toList();
            var paired =
                    evaluate(
                            IntStream.range(0, groups.size()).boxed().toList(),
                            localWorkers(),
                            index -> {
                                var g = groups.get(index);
                                var scores = new HintCases.Score[variants.size()];
                                for (int j = 0; j < variants.size(); j++) {
                                    int i = (index + j) % variants.size();
                                    scores[i] = exercise(g, services.get(i));
                                }
                                return new HintReport.Row(
                                        g, scores[0], scores[1], scores[2], scores[3]);
                            });
            var cost = bench(variants, groups);
            HintReport.write(
                    paired, cost, Hashing.sha256(json.writeValueAsString(settings.entries())));
            var old = run("rules", "原版", services.get(0), parsers.get(0), "baseline");
            run("rules", "简单词典", services.get(1), parsers.get(1), "dictionary");
            var previous = run("rules", "词表本体", services.get(2), parsers.get(2), "literal");
            var now = run("rules", "组合召回", services.get(3), parsers.get(3), "ontology");
            List<String> changes = new ArrayList<>();
            for (int i = 0; i < old.size(); i++) {
                var a = old.get(i);
                var b = now.get(i);
                assertThat(b.q().id()).isEqualTo(a.q().id());
                if (a.correct() != b.correct() || !a.type().equals(b.type())) {
                    changes.add(
                            a.q().id()
                                    + " "
                                    + a.type()
                                    + " "
                                    + a.verdict().outcome()
                                    + " → "
                                    + b.type()
                                    + " "
                                    + b.verdict().outcome());
                }
                assertThat(b.type()).as(a.q().id()).isEqualTo(a.type());
                if (a.correct() || previous.get(i).correct()) {
                    assertThat(b.correct()).as(a.q().id()).isTrue();
                }
                assertThat(b.verdict().outcome()).isNotEqualTo(Scorer.Outcome.WRONG_ANSWER);
            }
            Files.write(Path.of("target", "question-eval", "changes.txt"), changes);
            assertThat(meters.find("bi.hints.failures").counters()).isEmpty();
            assertThat(correct(now)).isGreaterThan(correct(old));
            assertHintGates(paired);
        } finally {
            meters.close();
        }
    }

    /** 图谱辅助单独开启、与业务词义同时开启，各自和未开启时逐题对照。 */
    @Test
    void compareGraphAssist() throws Exception {
        var meters = new SimpleMeterRegistry();
        try {
            Map<String, Discovery> variants = new LinkedHashMap<>();
            for (var hints : List.of(HintSettings.Mode.OFF, HintSettings.Mode.ACTIVE)) {
                String name = hints == HintSettings.Mode.OFF ? "原版" : "业务词义";
                variants.put(name, graphDiscovery(hints, GraphAssistSettings.Mode.OFF, meters));
                variants.put(
                        name + "+图谱",
                        graphDiscovery(hints, GraphAssistSettings.Mode.ACTIVE, meters));
            }
            Map<String, AgentService> services = new LinkedHashMap<>();
            variants.forEach((name, d) -> services.put(name, service(d)));
            Map<String, List<GraphCases.Score>> scores = new LinkedHashMap<>();
            var cases = GraphCases.load();
            for (var entry : services.entrySet()) {
                scores.put(
                        entry.getKey(),
                        evaluate(cases, localWorkers(), q -> exercise(q, entry.getValue())));
            }
            GraphCases.write(scores, graphCost(variants));
            assertThat(meters.find("bi.graph.assist.failures").counters()).isEmpty();
            for (String name : List.of("原版", "业务词义")) {
                assertNoRegression(name, variants, services);
                var before = scores.get(name);
                var after = scores.get(name + "+图谱");
                assertThat(after).noneMatch(GraphCases.Score::unusable);
                for (int i = 0; i < before.size(); i++) {
                    if (before.get(i).passed()) {
                        assertThat(after.get(i).passed()).as(name + before.get(i)).isTrue();
                    }
                }
                assertThat(after.stream().filter(GraphCases.Score::passed).count())
                        .isGreaterThan(before.stream().filter(GraphCases.Score::passed).count());
            }
        } finally {
            meters.close();
        }
    }

    private void assertNoRegression(
            String name, Map<String, Discovery> variants, Map<String, AgentService> services)
            throws Exception {
        String with = name + "+图谱";
        String id = name.equals("原版") ? "graph-rules" : "graph-hints";
        var old =
                run(
                        "rules",
                        name,
                        services.get(name),
                        EvaluationParsers.rules(catalog, queries, variants.get(name)),
                        id + "-base");
        var now =
                run(
                        "rules",
                        with,
                        services.get(with),
                        EvaluationParsers.rules(catalog, queries, variants.get(with)),
                        id);
        for (int i = 0; i < old.size(); i++) {
            String at = with + " " + old.get(i).q().id();
            assertThat(now.get(i).type()).as(at).isEqualTo(old.get(i).type());
            assertThat(now.get(i).correct() || !old.get(i).correct()).as(at).isTrue();
            assertThat(now.get(i).verdict().outcome())
                    .as(at)
                    .isNotEqualTo(Scorer.Outcome.WRONG_ANSWER);
        }
        var worse =
                evaluate(
                                HintCases.load(),
                                localWorkers(),
                                g -> {
                                    var before = exercise(g, services.get(name));
                                    var after = exercise(g, services.get(with));
                                    return regresses(after, before)
                                            ? g.id()
                                                    + "："
                                                    + before.detail()
                                                    + " → "
                                                    + after.detail()
                                            : "";
                                })
                        .stream()
                        .filter(detail -> !detail.isEmpty())
                        .toList();
        assertThat(worse).as(with).isEmpty();
    }

    private Discovery graphDiscovery(
            HintSettings.Mode hints, GraphAssistSettings.Mode assist, SimpleMeterRegistry meters) {
        var discovery =
                new Discovery(
                        semantics,
                        vectors,
                        new GraphIndex("", "", ""),
                        new HintSettings(hints, settings.entries()),
                        queries,
                        meters);
        discovery.setGraphAssist(new GraphAssist(new GraphAssistSettings(assist), queries, meters));
        return discovery;
    }

    private AgentService service(Discovery discovery) {
        return new AgentService(
                semantics,
                queries,
                EvaluationParsers.rules(catalog, queries, discovery),
                skills,
                executor,
                new ReviewAgent(),
                events,
                sessions,
                clock);
    }

    private GraphCases.Score exercise(GraphCases g, AgentService service) {
        Scope scope = g.scope();
        String session = service.createSession(scope, g.id()).id();
        service.ask(
                session,
                g.question(),
                scope,
                new AgentService.Ask(false, null, g.limits(), "rules"));
        var event = reply(session);
        JsonNode payload = json.valueToTree(event.payload());
        service.deleteSession(session, scope);
        var first = new HintCases.Reply(event.type(), payload);
        int answered = 0;
        // 整句替换依赖本会话实际展示的候选。每个分支独立重问，不能在空白会话里伪造一次点选。
        for (int i = 0;
                g.answerable()
                        && !"revise".equals(payload.path("kind").asString(""))
                        && i < first.options().size();
                i++) {
            String picked = service.createSession(scope, g.id()).id();
            try {
                service.ask(
                        picked,
                        g.question(),
                        scope,
                        new AgentService.Ask(false, null, g.limits(), "rules"));
                var offered = reply(picked);
                var current =
                        new HintCases.Reply(offered.type(), json.valueToTree(offered.payload()));
                assertThat(current.options()).as(g.id()).isEqualTo(first.options());
                service.ask(
                        picked,
                        g.question(),
                        scope,
                        new AgentService.Ask(false, current.choice(i), g.limits(), "rules"));
                if (reply(picked).type().equals("answer")) {
                    answered++;
                }
            } finally {
                service.deleteSession(picked, scope);
            }
        }
        return new GraphCases.Score(
                g, event.type(), first.options(), Scorer.shown(event.type(), payload), answered);
    }

    /** 先预热，再轮换顺序，只量建议分支。 */
    private Map<String, Long> graphCost(Map<String, Discovery> variants) throws Exception {
        var questions = GraphCases.load();
        var names = List.copyOf(variants.keySet());
        Map<String, List<Long>> samples = new LinkedHashMap<>();
        names.forEach(n -> samples.put(n, new ArrayList<>()));
        var model = semantics.current();
        var user = DemoModel.steward("eval-cost");
        for (int i = 0; i < questions.size() * 4; i++) {
            String text = questions.get(i % questions.size()).question();
            var request = new ParseOutcome.Clarify("选择指标", "append", text, List.of());
            for (int k = 0; k < names.size(); k++) {
                String name = names.get((k + i) % names.size());
                long start = System.nanoTime();
                Objects.requireNonNull(variants.get(name))
                        .suggest(request, text, model, user, false);
                if (i >= questions.size() * 2) {
                    samples.get(name).add((System.nanoTime() - start) / 1000);
                }
            }
        }
        Map<String, Long> out = new LinkedHashMap<>();
        samples.forEach((name, all) -> {
            all.sort(Long::compare);
            out.put(name, all.get((int) Math.ceil(0.95 * all.size()) - 1));
        });
        return out;
    }

    /** 汇总成绩之外，还要拦截每个旧版本能完成但新版本做错的案例。 */
    private static void assertHintGates(List<HintReport.Row> paired) {
        assertThat(paired)
                .noneMatch(r ->
                        regresses(r.ontology(), r.base()) || regresses(r.ontology(), r.literal()));
        for (String split : List.of("transfer", "novel")) {
            var sample =
                    paired.stream()
                            .filter(r ->
                                    split.equals("transfer")
                                            ? r.group().transferOov()
                                            : r.group().id().startsWith(split))
                            .toList();
            long improved =
                    sample.stream()
                            .filter(r -> r.ontology().passed() && !r.literal().passed())
                            .count();
            assertThat(improved)
                    .as(split)
                    .isGreaterThanOrEqualTo(split.equals("transfer") ? 7L : 18L);
            assertThat(sample).noneMatch(r -> r.ontology().wrong());
        }
        assertThat(paired).anyMatch(r -> r.dictionary().misleading() && !r.ontology().misleading());
        var hold = paired.stream().filter(r -> r.group().id().startsWith("reserve")).toList();
        assertThat(hold.stream().filter(r -> r.ontology().passed()).count())
                .isGreaterThanOrEqualTo(hold.stream().filter(r -> r.base().passed()).count() + 3)
                .isGreaterThan(hold.stream().filter(r -> r.dictionary().passed()).count());
    }

    private static boolean regresses(HintCases.Score now, HintCases.Score before) {
        return now.wrong() && !before.wrong()
                || now.misleading() && !before.misleading()
                || now.forbidden() && !before.forbidden()
                || !now.passed() && before.passed();
    }

    private HintCases.Score exercise(HintCases g, AgentService service) {
        String name = semantics.current().metric(g.metric()).orElseThrow().name();
        Scope scope = g.scope();
        String session = service.createSession(scope, g.id()).id();
        var first =
                send(
                        service,
                        g,
                        session,
                        g.positive(),
                        new AgentService.Ask(false, null, g.limits(), "rules"));
        int position = first.options().indexOf(name);
        var second =
                position < 0
                        ? first
                        : send(
                                service,
                                g,
                                session,
                                g.positive(),
                                new AgentService.Ask(
                                        false, first.choice(position), g.limits(), "rules"));
        String counterSession = service.createSession(scope, g.id()).id();
        var counter =
                send(
                        service,
                        g,
                        counterSession,
                        g.negative(),
                        new AgentService.Ask(false, null, g.limits(), "rules"));
        service.deleteSession(session, scope);
        service.deleteSession(counterSession, scope);
        return g.score(name, first, second, counter, new Scorer(time));
    }

    private HintCases.Reply send(
            AgentService service,
            HintCases group,
            String session,
            String q,
            AgentService.Ask options) {
        service.ask(session, q, group.scope(), options);
        var event = reply(session);
        return new HintCases.Reply(event.type(), json.valueToTree(event.payload()));
    }

    /** 只量本地建议分支，先预热，再轮换顺序，排除会话和实际取数。 */
    private Map<String, Long> bench(List<Discovery> variants, List<HintCases> groups) {
        var samples = variants.stream().map(v -> new ArrayList<Long>()).toList();
        var model = semantics.current();
        var user = DemoModel.steward("eval-cost");
        for (int i = 0; i < groups.size() * 4; i++) {
            var g = groups.get(i % groups.size());
            String text = (i / groups.size()) % 2 == 0 ? g.positive() : g.negative();
            var request = new ParseOutcome.Clarify("选择指标", "append", text, List.of());
            for (int k = 0; k < variants.size(); k++) {
                int j = (k + i) % variants.size();
                long start = System.nanoTime();
                variants.get(j).suggest(request, text, model, user, false);
                long elapsed = System.nanoTime() - start;
                if (i >= groups.size() * 2) {
                    samples.get(j).add(elapsed / 1000);
                }
            }
        }
        Map<String, Long> out = new LinkedHashMap<>();
        int index = 0;
        for (var group : samples) {
            group.sort(Long::compare);
            out.put(
                    List.of("原版", "词典", "词表本体", "组合召回").get(index++),
                    group.get((int) Math.ceil(0.95 * group.size()) - 1));
        }
        return out;
    }

    // ------------------------------------------------------------------ report

    private static void report(String id, String name, List<Row> rows, int workers)
            throws java.io.IOException {
        StringBuilder out = new StringBuilder("# 问数评测：" + name + "\n\n");
        long wrong =
                rows.stream()
                        .filter(r -> r.verdict().outcome() == Scorer.Outcome.WRONG_ANSWER)
                        .count();
        List<Row> asks = rows.stream().filter(r -> r.q().ask() != null).toList();
        List<Row> ranked =
                asks.stream()
                        .filter(r ->
                                r.q().ask().first() != null && r.type().equals("clarification"))
                        .toList();
        List<Row> refusals = rows.stream().filter(r -> r.q().refuse() != null).toList();
        List<Long> ms = rows.stream().map(Row::ms).sorted().toList();
        out.append("- 正确率 ").append(rate(correct(rows), rows.size()));
        out.append("\n- 错误执行率 ").append(rate(wrong, rows.size()));
        out.append("\n- 正确澄清率 ").append(rate(correct(asks), asks.size()));
        out.append("\n- 前 3 候选命中率 ")
                .append(rate(ranked.stream().filter(Row::top3).count(), ranked.size()));
        out.append("\n- 正确拒答率 ").append(rate(correct(refusals), refusals.size()));
        out.append("\n- 评测线程数 ").append(workers);
        out.append("\n- 耗时 P50 ").append(ms.get(ms.size() / 2)).append(" ms，P95 ");
        out.append(ms.get((int) Math.ceil(ms.size() * 0.95) - 1)).append(" ms\n");
        Map<String, List<Row>> groups = new LinkedHashMap<>();
        rows.forEach(r -> groups.computeIfAbsent(r.q().group(), k -> new ArrayList<>()).add(r));
        out.append("\n| 分类 | 题数 | 正确 | 错误执行 |\n|---|---|---|---|\n");
        groups.forEach((g, all) ->
                out.append(
                        "| %s | %d | %d | %d |%n"
                                .formatted(
                                        g,
                                        all.size(),
                                        correct(all),
                                        all.stream()
                                                .filter(r ->
                                                        r.verdict().outcome()
                                                                == Scorer.Outcome.WRONG_ANSWER)
                                                .count())));
        out.append("\n## 未通过\n\n");
        rows.stream()
                .filter(r -> !r.correct())
                .forEach(r ->
                        out.append(
                                "- `%s` %s [%s]：%s%n"
                                        .formatted(
                                                r.q().id(),
                                                r.q().q(),
                                                r.verdict().outcome(),
                                                r.verdict().why())));
        Path dir = Files.createDirectories(Path.of("target", "question-eval"));
        Files.writeString(dir.resolve(id + ".md"), out.toString().replace("\r\n", "\n"));
    }

    private static long correct(List<Row> rows) {
        return rows.stream().filter(Row::correct).count();
    }

    private static String rate(long part, long all) {
        return "%.1f%%（%d/%d）".formatted(all == 0 ? 0.0 : 100.0 * part / all, part, all);
    }
}
