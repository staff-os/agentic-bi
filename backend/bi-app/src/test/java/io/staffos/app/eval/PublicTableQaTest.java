package io.staffos.app.eval;

import static org.assertj.core.api.Assertions.assertThat;

import com.zaxxer.hikari.HikariDataSource;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.staffos.agent.AgentService;
import io.staffos.agent.DatasetPicker;
import io.staffos.agent.SessionStore;
import io.staffos.agent.event.SessionEventStore;
import io.staffos.agent.nlq.Unclear;
import io.staffos.agent.plan.PlanExecutor;
import io.staffos.app.config.EvaluationParsers;
import io.staffos.app.config.HintSettings;
import io.staffos.app.config.ModelCatalog;
import io.staffos.app.intelligence.Discovery;
import io.staffos.app.intelligence.GraphIndex;
import io.staffos.app.intelligence.VectorIndex;
import io.staffos.common.Scope;
import io.staffos.datasource.DataSourceService;
import io.staffos.datasource.DataSourceType;
import io.staffos.datasource.TableMeta;
import io.staffos.modeling.DatasetSpec;
import io.staffos.modeling.DatasetSpec.AggSpec;
import io.staffos.modeling.DatasetSpec.DimensionSpec;
import io.staffos.modeling.DatasetSpec.FieldSpec;
import io.staffos.modeling.DatasetSpec.MetricSpec;
import io.staffos.modeling.DatasetSpec.ValueSpec;
import io.staffos.modeling.ModelingService;
import io.staffos.modeling.SpecCompiler;
import io.staffos.query.QueryService;
import io.staffos.query.demo.DemoModel;
import io.staffos.query.protocol.SemanticQuery;
import io.staffos.review.ReviewAgent;
import io.staffos.semantic.model.Enums.Additivity;
import io.staffos.semantic.model.Enums.AggFunction;
import io.staffos.semantic.model.Enums.DimensionType;
import io.staffos.semantic.model.Enums.Polarity;
import io.staffos.semantic.model.Enums.SemanticType;
import io.staffos.semantic.model.Hint;
import io.staffos.semantic.model.SemanticModel;
import io.staffos.semantic.service.SemanticRepository;
import io.staffos.skill.SkillRegistry;
import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import tools.jackson.databind.json.JsonMapper;

/** 使用独立数据库执行公开题。建模只接收表元数据和维值，标准答案由独立进程在运行结束后读取。 */
@SpringBootTest
@ActiveProfiles({"dev", "test"})
@TestPropertySource(
        properties = {
            "spring.datasource.url=jdbc:h2:mem:public_p4;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH;DB_CLOSE_DELAY=-1",
            "BI_PGVECTOR_ENABLED=false",
            "BI_NEO4J_URL=",
            "BI_PLATFORM_LLM_ENABLED=${BI_P5_ENABLE:false}"
        })
@EnabledIfEnvironmentVariable(named = "BI_P4_INPUT", matches = ".+")
class PublicTableQaTest {
    @Autowired DataSourceService sources;
    @Autowired ModelingService modeling;
    @Autowired SemanticRepository semantics;
    @Autowired QueryService queries;
    @Autowired ModelCatalog catalog;
    @Autowired VectorIndex vectors;
    @Autowired SessionStore sessions;
    @Autowired SessionEventStore events;
    @Autowired SkillRegistry skills;
    @Autowired PlanExecutor executor;
    @Autowired Clock clock;
    @Autowired JsonMapper json;

    private static final String SOURCE = "p4_tableqa";
    private static final String USER = "p4_eval";
    private static final Set<String> REPLIES =
            Set.of("answer", "clarification", "dialogue", "error", "out_of_scope", "plan_proposed");

    record Input(String key, String question) {}

    record Spec(DatasetSpec dataset, List<Hint> hints) {}

    record Audit(String field, String function, Object value) {}

    record Measurement(
            String key,
            int fields,
            int protectedFields,
            int recognizedNames,
            int numericMeasures,
            int suggestedMetrics,
            long readyLinks,
            List<Audit> audit,
            long nanos) {}

    record Result(
            String key,
            String arm,
            String type,
            Object payload,
            int hints,
            long nanos,
            List<String> calls,
            @Nullable String reason) {}

    @Test
    void runFrozen() throws IOException {
        Path root = Path.of(System.getenv("BI_P4_INPUT"));
        try (var pool = new HikariDataSource()) {
            var db =
                    Boolean.parseBoolean(System.getenv("BI_P5_HOLDOUT"))
                            ? "p5_blind"
                            : "p4_tableqa";
            if (Boolean.parseBoolean(System.getenv("BI_P5BC_HOLDOUT"))) {
                db = "p5bc_blind";
            }
            boolean supplemental = Boolean.parseBoolean(System.getenv("BI_P5_REPLICA"));
            if (supplemental) {
                db = "p5bc_replica";
            }
            pool.setJdbcUrl("jdbc:postgresql://127.0.0.1:18497/" + db);
            pool.setUsername("p4_reader");
            pool.setPassword(System.getenv("BI_P4_PASSWORD"));
            pool.setReadOnly(true);
            pool.setMaximumPoolSize(3);
            var jdbc = new JdbcTemplate(pool);
            assertThat(jdbc.queryForObject("SHOW transaction_read_only", String.class))
                    .isEqualTo("on");
            sources.registerBuiltIn(
                    new DataSourceService.BuiltIn(
                            SOURCE, "公开业务表", "", DataSourceType.POSTGRESQL, pool));
            sources.sync("*", SOURCE);
            List<TableMeta> tables =
                    sources.tables("t1", SOURCE).stream()
                            .filter(t -> t.name().matches("p[0-9]{4}"))
                            .toList();
            assertThat(tables).hasSizeGreaterThanOrEqualTo(supplemental ? 220 : 300);
            var base = semantics.current();
            var inputs =
                    Files.readAllLines(root.resolve("questions.jsonl")).stream()
                            .map(l -> json.readValue(l, Input.class))
                            .toList();
            assertThat(inputs.stream().map(Input::key))
                    .doesNotHaveDuplicates()
                    .containsExactlyInAnyOrderElementsOf(
                            tables.stream().map(TableMeta::name).toList());
            if (System.getenv("BI_P5_REPLAY") != null) {
                replay(root, inputs, tables, base, jdbc);
                return;
            }
            try (var output =
                            Files.newBufferedWriter(
                                    root.resolve("answers.jsonl"),
                                    java.nio.file.StandardOpenOption.CREATE_NEW);
                    var models =
                            Files.newBufferedWriter(
                                    root.resolve("modeling.jsonl"),
                                    java.nio.file.StandardOpenOption.CREATE_NEW)) {
                for (int index = 0; index < inputs.size(); index++) {
                    var input = inputs.get(index);
                    var table =
                            tables.stream()
                                    .filter(t -> t.name().equals(input.key()))
                                    .findFirst()
                                    .orElseThrow();
                    var draft = measure(table, models, base);
                    var rows = jdbc.queryForList("SELECT * FROM " + table.name());
                    var plain = spec(draft, table, rows, false);
                    var enriched = spec(draft, table, rows, true);
                    for (int j = 0; j < 3; j++) {
                        int arm = (index + j) % 3;
                        evaluate(input, table, base, arm == 0 ? plain : enriched, arm, output);
                    }
                }
            }
        }
    }

    // 固定已观测到的模型响应，仅重放最后一道取数检查，不读取标准查询和答案。
    private void replay(
            Path root,
            List<Input> inputs,
            List<TableMeta> tables,
            SemanticModel base,
            JdbcTemplate jdbc)
            throws IOException {
        var lookup = new LinkedHashMap<String, Input>();
        var snapshots = new LinkedHashMap<String, SemanticModel>();
        inputs.forEach(input -> lookup.put(input.key(), input));
        var scope = DemoModel.admin(USER);
        try (var writer =
                Files.newBufferedWriter(
                        root.resolve("answers.jsonl"),
                        java.nio.file.StandardOpenOption.CREATE_NEW)) {
            for (var line : Files.readAllLines(root.resolve("captured.jsonl"))) {
                var captured = json.readValue(line, Result.class);
                if (!"active".equals(captured.arm()) || !"answer".equals(captured.type())) {
                    write(writer, captured);
                    continue;
                }
                var input = java.util.Objects.requireNonNull(lookup.get(captured.key()));
                var table =
                        tables.stream()
                                .filter(t -> t.name().equals(input.key()))
                                .findFirst()
                                .orElseThrow();
                var candidate =
                        snapshots.computeIfAbsent(
                                input.key(),
                                ignored -> {
                                    var draft =
                                            modeling.create(
                                                            "t1",
                                                            USER,
                                                            new ModelingService.CreateRequest(
                                                                    input.key(),
                                                                    input.key(),
                                                                    null,
                                                                    "trade",
                                                                    SOURCE,
                                                                    input.key()))
                                                    .draft();
                                    var spec =
                                            spec(
                                                    draft,
                                                    table,
                                                    jdbc.queryForList(
                                                            "SELECT * FROM " + table.name()),
                                                    true);
                                    return SpecCompiler.apply(
                                                    base.toBuilder(),
                                                    base,
                                                    spec.dataset(),
                                                    null,
                                                    DataSourceType.POSTGRESQL,
                                                    List.of(table),
                                                    "*",
                                                    USER,
                                                    queries.today())
                                            .build();
                                });
                var query =
                        json.convertValue(
                                ((Map<?, ?>) captured.payload()).get("query"), SemanticQuery.class);
                var issue =
                        io.staffos.agent.nlq.TableExecutionCheck.issue(
                                input.question(), candidate, scope, input.key(), query);
                if (issue.isPresent()) {
                    write(
                            writer,
                            new Result(
                                    input.key(),
                                    "active",
                                    "clarification",
                                    Map.of("question", issue.get(), "safety", true),
                                    captured.hints(),
                                    captured.nanos(),
                                    captured.calls(),
                                    null));
                } else {
                    queries.compile(query, candidate, scope);
                    write(writer, captured);
                }
            }
        }
    }

    private DatasetSpec measure(TableMeta table, BufferedWriter out, SemanticModel base)
            throws IOException {
        long start = System.nanoTime();
        var key = table.name();
        var request = new ModelingService.CreateRequest(key, key, null, "trade", SOURCE, key);
        var draft = modeling.create("t1", USER, request).draft();
        var actor = DemoModel.admin(USER);
        var auto = modeling.automatic(actor, key, draft, 0);
        var advice = auto.preview(actor, 0);
        long elapsed = System.nanoTime() - start;
        int protectedFields = 0;
        int matched = 0;
        int measures = 0;
        for (var f : advice.fields()) {
            if ("snapshot_day".equals(f.key())) {
                continue;
            }
            if (f.protectedField()) {
                protectedFields++;
            }
            if (f.role() == SemanticType.MEASURE) {
                measures++;
            }
            if (table.columns().stream()
                    .anyMatch(c -> c.name().equals(f.key()) && f.name().equals(c.remarks()))) {
                matched++;
            }
        }
        write(
                out,
                new Measurement(
                        key,
                        table.columns().size() - 1,
                        protectedFields,
                        matched,
                        measures,
                        advice.metrics().size(),
                        advice.relations().stream().filter(r -> r.status().equals("READY")).count(),
                        auditAggregates(table, draft, auto, advice, base),
                        elapsed));
        return draft;
    }

    private List<Audit> auditAggregates(
            TableMeta table,
            DatasetSpec draft,
            io.staffos.modeling.AutoModeler auto,
            io.staffos.modeling.AutoModeler.Advice advice,
            SemanticModel base) {
        if (advice.metrics().isEmpty()) {
            return List.of();
        }
        var scope = DemoModel.admin(USER);
        var choices = advice.metrics().stream().map(m -> "metric:" + m.key()).toList();
        var next =
                auto.apply(
                        scope,
                        new io.staffos.modeling.AutoModeler.Adoption(
                                0, draft, advice.signature(), choices));
        var candidate =
                SpecCompiler.apply(
                                base.toBuilder(),
                                base,
                                next,
                                null,
                                DataSourceType.POSTGRESQL,
                                List.of(table),
                                "*",
                                USER,
                                queries.today())
                        .build();
        List<Audit> results = new ArrayList<>();
        for (var m : next.metrics()) {
            var agg = java.util.Objects.requireNonNull(m.aggregation());
            var q =
                    new SemanticQuery(
                            "semq/v1",
                            null,
                            List.of(SemanticQuery.MetricRef.of(m.key())),
                            List.of(),
                            List.of(),
                            null,
                            null,
                            null,
                            List.of(),
                            100,
                            null);
            var result = queries.execute(q, candidate, scope);
            assertThat(result.rows()).hasSize(1);
            results.add(
                    new Audit(
                            agg.field(),
                            agg.function().name(),
                            result.rows().getFirst().get(m.key())));
        }
        return results;
    }

    private void evaluate(
            Input input,
            TableMeta table,
            SemanticModel base,
            Spec spec,
            int arm,
            BufferedWriter output)
            throws IOException {
        var settings =
                new HintSettings(
                        arm == 2 ? HintSettings.Mode.ACTIVE : HintSettings.Mode.OFF,
                        arm == 2 ? spec.hints() : List.of());
        long version = semantics.current().version() + 1;
        semantics.update(ignored ->
                SpecCompiler.apply(
                        base.toBuilder().version(version),
                        base,
                        spec.dataset(),
                        null,
                        DataSourceType.POSTGRESQL,
                        List.of(table),
                        "*",
                        USER,
                        queries.today()));
        var meters = new SimpleMeterRegistry();
        try {
            var discovery =
                    new Discovery(
                            semantics,
                            vectors,
                            new GraphIndex("", "", ""),
                            settings,
                            queries,
                            meters);
            var calls = new ArrayList<String>();
            boolean live = arm == 2 && Boolean.parseBoolean(System.getenv("BI_P5_ENABLE"));
            var parser =
                    live
                            ? EvaluationParsers.model(
                                    catalog,
                                    queries,
                                    discovery,
                                    Integer.parseInt(System.getenv("BI_P5_MODEL_PORT")),
                                    calls::add)
                            : EvaluationParsers.rules(catalog, queries, discovery);
            var service =
                    new AgentService(
                            semantics,
                            queries,
                            parser,
                            skills,
                            executor,
                            new ReviewAgent(),
                            events,
                            sessions,
                            clock);
            var scope = DemoModel.admin(USER);
            var id = service.createSession(scope, "P4").id();
            long start = System.nanoTime();
            try {
                service.ask(
                        id,
                        input.question(),
                        scope,
                        new AgentService.Ask(
                                true, null, List.of(input.key()), live ? "environment" : "rules"));
                var replies =
                        events.after(id, 0).stream()
                                .filter(e -> REPLIES.contains(e.type()))
                                .toList();
                var reply =
                        replies.stream()
                                .filter(e -> e.type().equals("answer"))
                                .findFirst()
                                .orElseGet(() -> replies.getLast());
                write(
                        output,
                        new Result(
                                input.key(),
                                List.of("plain", "semantic", "active").get(arm),
                                reply.type(),
                                reply.payload(),
                                settings.entries().size(),
                                System.nanoTime() - start,
                                calls,
                                "clarification".equals(reply.type()) ? why(input, scope) : null));
            } finally {
                service.deleteSession(id, scope);
            }
        } finally {
            meters.close();
        }
    }

    /** 单表识别答不了的原因，用来决定先补哪一类。 */
    private String why(Input input, Scope scope) {
        Unclear reason =
                DatasetPicker.why(input.question(), input.key(), semantics.current(), scope);
        return reason == null ? "OTHER" : reason.name();
    }

    private void write(BufferedWriter file, Object row) throws IOException {
        file.write(json.writeValueAsString(row));
        file.newLine();
        file.flush();
    }

    // 每组使用相同的指标、原始口径和数据。业务词来自列名和固定词典，不读取提问或答案。
    private static Spec spec(
            DatasetSpec draft, TableMeta table, List<Map<String, Object>> rows, boolean rich) {
        List<FieldSpec> fields = new ArrayList<>();
        List<DimensionSpec> dims = new ArrayList<>();
        List<MetricSpec> metrics = new ArrayList<>();
        List<Hint> hints = new ArrayList<>();
        String key = draft.key();
        for (var f : draft.fields()) {
            if (f.hidden() || f.suspectedSensitive() || f.column().equals("snapshot_day")) {
                fields.add(f);
                continue;
            }
            var col =
                    table.columns().stream()
                            .filter(c -> c.name().equals(f.column()))
                            .findFirst()
                            .orElseThrow();
            String label = java.util.Objects.toString(col.remarks(), f.name()).strip();
            if (label.isBlank()) {
                label = f.key();
            }
            int i = Integer.parseInt(f.column().substring(4));
            boolean numeric = col.dataType().matches("(?i).*float.*|.*double.*|.*numeric.*");
            String dim = key + "_d" + i;
            fields.add(
                    new FieldSpec(
                            f.key(),
                            f.alias(),
                            f.column(),
                            f.dataType(),
                            numeric ? SemanticType.MEASURE : SemanticType.DIMENSION,
                            label,
                            f.description(),
                            f.sensitivity(),
                            false,
                            numeric ? null : dim,
                            false,
                            null));
            List<String> words = rich ? aliases(label) : List.of();
            if (!numeric) {
                List<ValueSpec> values =
                        rich
                                ? rows.stream()
                                        .map(r -> r.get(f.column()))
                                        .filter(java.util.Objects::nonNull)
                                        .map(Object::toString)
                                        .filter(v -> !v.isBlank())
                                        .distinct()
                                        .map(v -> new ValueSpec(v, List.of()))
                                        .toList()
                                : List.of();
                dims.add(new DimensionSpec(dim, label, words, DimensionType.NORMAL, null, values));
            }
            addMetrics(key, i, f.key(), label, words, numeric, rich, metrics, hints);
        }
        var dataset =
                new DatasetSpec(
                        key,
                        key,
                        "公开统计截面",
                        "trade",
                        SOURCE,
                        "原表每行",
                        "",
                        draft.base(),
                        List.of(),
                        "snapshot_day",
                        fields,
                        dims,
                        metrics,
                        List.of(),
                        List.of());
        return new Spec(dataset, hints);
    }

    private static void addMetrics(
            String key,
            int index,
            String field,
            String label,
            List<String> words,
            boolean numeric,
            boolean rich,
            List<MetricSpec> metrics,
            List<Hint> hints) {
        var ops =
                numeric
                        ? List.of(
                                AggFunction.SUM,
                                AggFunction.AVG,
                                AggFunction.MAX,
                                AggFunction.MIN,
                                AggFunction.COUNT)
                        : List.of(AggFunction.COUNT);
        for (var op : ops) {
            String id = key + "_m" + index + "_" + op.name().toLowerCase(java.util.Locale.ROOT);
            String prefix =
                    switch (op) {
                        case AVG -> "平均";
                        case MAX -> "最大";
                        case MIN -> "最小";
                        default -> "";
                    };
            String suffix = op == AggFunction.COUNT ? "数量" : "";
            String name = prefix + label + suffix;
            var aliases =
                    words.stream()
                            .map(w -> prefix + w + suffix)
                            .filter(w -> !w.equals(name))
                            .toList();
            boolean rate = label.matches(".*[%％].*");
            boolean money = label.matches(".*[（(]元[）)].*");
            String unit = op == AggFunction.COUNT ? "条" : rate ? "%" : money ? "CNY" : "";
            metrics.add(
                    new MetricSpec(
                            id,
                            name,
                            aliases,
                            label,
                            new AggSpec(op, field),
                            null,
                            null,
                            List.of(),
                            Additivity.ADDITIVE,
                            unit,
                            "number",
                            Polarity.NEUTRAL,
                            null));
            if (rich && (rate || money) && op == AggFunction.SUM) {
                var phrases =
                        java.util.stream.Stream.concat(
                                        words.stream(), java.util.stream.Stream.of(label))
                                .map(Hint::normalize)
                                .filter(s -> s.matches("[\\p{L}\\p{N}]{2,40}"))
                                .distinct()
                                .toList();
                if (!phrases.isEmpty()) {
                    hints.add(
                            new Hint(
                                    "t1",
                                    "trade",
                                    id,
                                    rate ? Hint.Measure.RATE : Hint.Measure.AMOUNT,
                                    phrases,
                                    new Hint.EvidenceRef(key, id + "@v1", "按原始报表列口径查询"),
                                    null));
                }
            }
        }
    }

    private static List<String> aliases(String label) {
        String clean = label.replaceAll("[（(][^()（）]*[）)]", "").replaceAll("[^\\p{L}\\p{N}]", "");
        List<String> names = new ArrayList<>();
        names.add(clean);
        for (var group :
                List.of(
                        "营业收入 营收 营业额",
                        "净利润 净利",
                        "证券简称 股票简称 公司简称",
                        "公司名称 企业名称",
                        "均价 平均价格",
                        "成交量 成交数量",
                        "总市值 市值",
                        "增长率 增速",
                        "收盘价 收市价",
                        "市盈率 PE",
                        "市净率 PB",
                        "每股收益 EPS",
                        "净资产收益率 ROE")) {
            var terms = List.of(group.split(" "));
            if (terms.contains(clean)) {
                names.addAll(terms);
            }
        }
        return names.stream().filter(v -> v.length() >= 2 && !v.equals(label)).distinct().toList();
    }

    @Autowired io.staffos.app.intelligence.HintGovernance governance;

    // 盲测后单独演练。用同一影院的两个真实报表字段检验修订、异人审批和回滚。
    @Test
    @EnabledIfEnvironmentVariable(named = "BI_P4_MAINTENANCE", matches = "true")
    void maintenance() throws IOException {
        Path root = Path.of(System.getenv("BI_P4_INPUT"));
        try (var pool = new HikariDataSource();
                var out =
                        Files.newBufferedWriter(
                                root.resolve("maintenance.jsonl"),
                                java.nio.file.StandardOpenOption.CREATE_NEW)) {
            pool.setJdbcUrl("jdbc:postgresql://127.0.0.1:18497/p4_tableqa");
            pool.setUsername("p4_reader");
            pool.setPassword(System.getenv("BI_P4_PASSWORD"));
            pool.setReadOnly(true);
            var jdbc = new JdbcTemplate(pool);
            sources.registerBuiltIn(
                    new DataSourceService.BuiltIn(
                            SOURCE, "公开业务表", "", DataSourceType.POSTGRESQL, pool));
            sources.sync("*", SOURCE);
            var table =
                    sources.tables("t1", SOURCE).stream()
                            .filter(t -> t.name().equals("p0085"))
                            .findFirst()
                            .orElseThrow();
            var draft =
                    modeling.create(
                                    "t1",
                                    USER,
                                    new ModelingService.CreateRequest(
                                            "cinema", "影院周报", null, "trade", SOURCE, "p0085"))
                            .draft();
            var spec = spec(draft, table, jdbc.queryForList("SELECT * FROM p0085"), true).dataset();
            var metrics =
                    spec.metrics().stream()
                            .filter(m -> m.unit().equals("CNY") && m.key().endsWith("_sum"))
                            .map(m ->
                                    new MetricSpec(
                                            m.key(),
                                            m.name().replace("（元）", ""),
                                            List.of(),
                                            m.description(),
                                            m.aggregation(),
                                            null,
                                            null,
                                            List.of(),
                                            m.additivity(),
                                            m.unit(),
                                            m.format(),
                                            m.polarity(),
                                            null))
                            .toList();
            assertThat(metrics).hasSize(2);
            var ready =
                    new DatasetSpec(
                            "cinema",
                            "影院周报",
                            "公开影院票房排行",
                            "trade",
                            SOURCE,
                            "影院周报每行",
                            "",
                            draft.base(),
                            List.of(),
                            "snapshot_day",
                            spec.fields(),
                            spec.dimensions(),
                            metrics,
                            List.of(),
                            List.of());
            var saved = modeling.save("t1", USER, "cinema", ready, 0);
            modeling.publish("t1", USER, "cinema", saved.version());
            // 保留被拦截的歧义说法，对同一业务指标另提明确说法，不能将其记作原例已修复。
            var phrases = List.of("单屏进账", "单厅日均进账", "单厅单日票款");
            for (int round = 0; round < phrases.size(); round++) {
                var who = DemoModel.admin(USER);
                var m = metrics.get(Math.min(round, 1));
                var term = phrases.get(round);
                String q = "首都电影院西单店" + term;
                long start = System.nanoTime();
                var edit =
                        new io.staffos.app.intelligence.HintGovernance.Edit(
                                "",
                                m.name(),
                                m.key(),
                                m.description(),
                                "影院周报原表",
                                List.of(term),
                                List.of(q),
                                List.of("首都电影院西单店" + term + "占比"),
                                true);
                var proposal =
                        governance.save(
                                who,
                                null,
                                new io.staffos.app.intelligence.HintGovernance.DraftRequest(
                                        "p4-round-" + round,
                                        governance.workspace(who).version(),
                                        0,
                                        edit));
                recordRun(proposal, start, false, out);
            }
            var who = DemoModel.admin(USER);
            long version = governance.workspace(who).version();
            if (version >= 2) {
                long start = System.nanoTime();
                var restore =
                        governance.restore(
                                who,
                                1,
                                new io.staffos.app.intelligence.HintGovernance.RestoreRequest(
                                        "p4-restore", version));
                recordRun(restore, start, true, out);
            }
        }
    }

    private void recordRun(
            io.staffos.app.intelligence.HintStore.Proposal p,
            long start,
            boolean restore,
            BufferedWriter out)
            throws IOException {
        var who = DemoModel.admin(USER);
        long saved = System.nanoTime();
        var test = governance.evaluate(who, p.id(), p.generation());
        long replayed = System.nanoTime();
        if (test.passed()) {
            var ready = governance.detail(who, p.id());
            governance.review(
                    DemoModel.admin("independent_reviewer"),
                    p.id(),
                    new io.staffos.app.intelligence.HintGovernance.HintReviewRequest(
                            ready.generation(), test.id(), "按报表单位复核", restore),
                    true);
        }
        long reviewed = System.nanoTime();
        write(
                out,
                Map.of(
                        "samples",
                        test.samples(),
                        "passed",
                        test.passed(),
                        "before",
                        test.before(),
                        "after",
                        test.after(),
                        "restore",
                        restore,
                        "version",
                        governance.workspace(who).version(),
                        "saveNanos",
                        saved - start,
                        "replayNanos",
                        replayed - saved,
                        "reviewNanos",
                        reviewed - replayed));
    }
}
