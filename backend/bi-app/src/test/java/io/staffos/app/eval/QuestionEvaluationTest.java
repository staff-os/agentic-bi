package io.staffos.app.eval;

import static org.assertj.core.api.Assertions.assertThat;

import io.staffos.agent.AgentService;
import io.staffos.agent.SessionStore;
import io.staffos.agent.event.SessionEvent;
import io.staffos.agent.event.SessionEventStore;
import io.staffos.agent.nlq.QuestionParser;
import io.staffos.agent.plan.PlanExecutor;
import io.staffos.common.Scope;
import io.staffos.query.QueryService;
import io.staffos.query.demo.DemoModel;
import io.staffos.query.time.TimeResolver;
import io.staffos.review.ReviewAgent;
import io.staffos.semantic.model.Dimension;
import io.staffos.semantic.model.SemanticModel;
import io.staffos.semantic.service.InMemorySemanticRepository;
import io.staffos.semantic.service.SemanticRepository;
import io.staffos.skill.SkillRegistry;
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
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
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
@ActiveProfiles({"dev", "test"})
@TestPropertySource(
    properties =
        "spring.datasource.url=jdbc:h2:mem:questionEval;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH;DB_CLOSE_DELAY=-1")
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

  /** One scored question. */
  private record Row(Question q, String type, Scorer.Verdict verdict, boolean top3, long ms) {
    boolean correct() {
      return verdict.outcome() == Scorer.Outcome.CORRECT;
    }
  }

  @Test
  void rulesKeepWhatTheyGetRight() throws Exception {
    List<Row> rows = run("rules", "规则引擎");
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

  /** Measures the deployment model; set BI_PLATFORM_LLM_ENABLED and the BI_LLM_* variables too. */
  @Test
  @EnabledIfEnvironmentVariable(named = "BI_EVAL_MODEL", matches = "true")
  void measuresTheDeploymentModel() throws Exception {
    assertThat(run("environment", "部署模型")).isNotEmpty();
  }

  private List<Row> run(String modelId, String name) throws Exception {
    assertThat(time.today()).as("题集按这一天标注").isEqualTo(LocalDate.of(2026, 12, 15));
    AgentService sameName = withSharedNames();
    Scorer scorer = new Scorer(time);
    List<Row> rows = new ArrayList<>();
    for (Question q : Question.load()) {
      rows.add(ask(q, "same_name".equals(q.model()) ? sameName : agent, modelId, scorer));
    }
    report(modelId, name, rows);
    return rows;
  }

  private Row ask(Question q, AgentService service, String modelId, Scorer scorer) {
    Scope scope =
        switch (q.as() == null ? "steward" : q.as()) {
          case "steward" -> DemoModel.steward("eval-steward");
          case "east" -> DemoModel.analyst("eval-east", "华东");
          case "guest" -> DemoModel.guest("eval-guest");
          default -> throw new IllegalArgumentException("Unknown user " + q.as());
        };
    var how = new AgentService.Ask(false, null, Question.orEmpty(q.limit()), modelId);
    String session = service.createSession(scope, q.id()).id();
    for (String before : Question.orEmpty(q.after())) {
      service.ask(session, before, scope, how);
      assertThat(reply(session).type()).as(q.id() + " 的上文「" + before + "」").isEqualTo("answer");
    }
    long start = System.nanoTime();
    service.ask(session, q.q(), scope, how);
    long ms = (System.nanoTime() - start) / 1_000_000;
    SessionEvent last = reply(session);
    JsonNode payload = json.valueToTree(last.payload());
    Question.Ask ask = q.ask();
    return new Row(
        q,
        last.type(),
        scorer.score(q, last.type(), payload),
        ask != null && ask.first() != null && Scorer.offers(ask, payload),
        ms);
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
  private AgentService withSharedNames() {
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
        parser,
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

  // ------------------------------------------------------------------ report

  private static void report(String id, String name, List<Row> rows) throws java.io.IOException {
    StringBuilder out = new StringBuilder("# 问数评测：" + name + "\n\n");
    long wrong =
        rows.stream().filter(r -> r.verdict().outcome() == Scorer.Outcome.WRONG_ANSWER).count();
    List<Row> asks = rows.stream().filter(r -> r.q().ask() != null).toList();
    List<Row> ranked =
        asks.stream()
            .filter(r -> r.q().ask().first() != null && r.type().equals("clarification"))
            .toList();
    List<Row> refusals = rows.stream().filter(r -> r.q().refuse() != null).toList();
    List<Long> ms = rows.stream().map(Row::ms).sorted().toList();
    out.append("- 正确率 ").append(rate(correct(rows), rows.size()));
    out.append("\n- 错误执行率 ").append(rate(wrong, rows.size()));
    out.append("\n- 正确澄清率 ").append(rate(correct(asks), asks.size()));
    out.append("\n- 前 3 候选命中率 ")
        .append(rate(ranked.stream().filter(Row::top3).count(), ranked.size()));
    out.append("\n- 正确拒答率 ").append(rate(correct(refusals), refusals.size()));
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
                        .filter(r -> r.verdict().outcome() == Scorer.Outcome.WRONG_ANSWER)
                        .count())));
    out.append("\n## 未通过\n\n");
    rows.stream()
        .filter(r -> !r.correct())
        .forEach(r ->
            out.append(
                "- `%s` %s [%s]：%s%n"
                    .formatted(r.q().id(), r.q().q(), r.verdict().outcome(), r.verdict().why())));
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
