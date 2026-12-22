package io.staffos.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import io.staffos.agent.AgentService;
import io.staffos.app.store.SharedSemantics;
import io.staffos.common.BiException;
import io.staffos.common.Scope;
import io.staffos.evolution.ProposalMiner;
import io.staffos.semantic.model.BusinessTerm;
import io.staffos.semantic.model.SemanticModel;
import io.staffos.semantic.model.UsageRule;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.TestPropertySource;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/** 租户用词、使用说明和自动建议，使用独立元数据库。 */
@TestPropertySource(
    properties =
        "spring.datasource.url=jdbc:h2:mem:words;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH;DB_CLOSE_DELAY=-1")
class BusinessWordsApiTest extends ApiTestSupport {
  private static final String EVOLUTION = "/api/v1/evolution";
  private static final String RULES = "/api/v1/semantic/rules";
  @Autowired SharedSemantics semantics;
  @Autowired JdbcClient jdbc;
  @Autowired JsonMapper mapper;
  @Autowired ProposalMiner miner;
  @Autowired AgentService agent;

  @AfterEach
  void clean() {
    semantics.update(b -> {
      semantics.current().terms().forEach(t -> b.removeTerm(t.id()));
      semantics.current().rules().forEach(r -> b.removeRule(r.id()));
      return b;
    });
  }

  private String session(String token) throws Exception {
    return JsonPath.read(body(json(post("/api/v1/sessions"), token, q("{'title':'用词'}"))), "$.id");
  }

  private Map<String, Object> ask(
      String token, String sid, Map<String, Object> message, String type) throws Exception {
    String base = "/api/v1/sessions/" + sid;
    int before =
        list(body(as(get(base + "/history"), token)), "$[?(@.type == 'turn_done')]").size();
    mvc.perform(json(post(base + "/messages"), token, mapper.writeValueAsString(message)))
        .andExpect(status().isAccepted());
    long deadline = System.nanoTime() + Duration.ofSeconds(60).toNanos();
    while (System.nanoTime() < deadline) {
      String history = body(as(get(base + "/history"), token));
      if (list(history, "$[?(@.type == 'turn_done')]").size() > before) {
        List<Map<String, Object>> found = list(history, "$[?(@.type == '" + type + "')].payload");
        assertThat(found).as("%s in %s", type, history).isNotEmpty();
        return found.getLast();
      }
      Thread.sleep(50);
    }
    throw new AssertionError("Turn did not finish");
  }

  private String rule(String json) throws Exception {
    return JsonPath.read(body(json(post(RULES), token("sam"), q(json))), "$.id");
  }

  @Test
  void repeatedChoicesBecomeOneCardAndTheWordWorksOnlyHere() throws Exception {
    String alice = token("alice");
    String bob = token("bob");
    String sam = token("sam");
    for (String user : List.of(alice, bob, alice)) {
      String sid = session(user);
      Map<String, Object> asked = ask(user, sid, Map.of("text", "昨天流水额是多少"), "clarification");
      assertThat(asked).containsEntry("unrecognized", Map.of("word", "流水额", "kind", "METRIC"));
      String gmv =
          JsonPath.<List<String>>read(
                  mapper.writeValueAsString(asked), "$.options[?(@.value == 'GMV')].label")
              .getFirst();
      // 选完指标后仍会追问没读懂的词，避免悄悄丢掉条件；首次选择已足够说明用户的意思。
      ask(
          user,
          sid,
          Map.of(
              "text",
              "昨天流水额是多少",
              "choice",
              Map.of("kind", "append", "text", "昨天流水额是多少", "value", "GMV", "label", gmv)),
          "clarification");
    }
    miner.run();
    miner.run();
    List<Map<String, Object>> cards =
        list(body(as(get(EVOLUTION + "/cards"), sam)), "$[?(@.type == 'METRIC_SYNONYM')]");
    assertThat(cards).hasSize(1);
    assertThat(cards.getFirst())
        .containsEntry("people", 2)
        .containsEntry("times", 3)
        .containsEntry("proposedBy", "自动发现");
    assertThat(String.valueOf(cards.getFirst().get("evidence"))).doesNotContain("昨天");

    String card = EVOLUTION + "/cards/" + cards.getFirst().get("id");
    body(as(post(card + "/check"), sam));
    mvc.perform(json(post(card + "/confirm"), sam, q("{'note':'业务方确认'}")))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.status").value("ACTIVE"));
    ask(alice, session(alice), Map.of("text", "昨天流水额是多少"), "answer");
    assertThat(body(as(get("/api/v1/semantic/catalog"), alice))).contains("流水额");
    assertThat(semantics.current("t2").metric("gmv").orElseThrow().synonyms())
        .doesNotContain("流水额");
    mvc.perform(as(get(EVOLUTION + "/words"), sam))
        .andExpect(jsonPath("$[0].text").value("流水额"))
        .andExpect(jsonPath("$[0].shared").value(false))
        .andExpect(jsonPath("$[0].revocable").value(true))
        .andExpect(jsonPath("$[0].shareable").value(false));
    mvc.perform(as(get(EVOLUTION + "/words"), alice)).andExpect(status().isForbidden());
    mvc.perform(as(post(card + "/share"), sam)).andExpect(status().isForbidden());
    mvc.perform(as(post(card + "/share"), token("ada"))).andExpect(status().isOk());
    assertThat(semantics.current("t2").metric("gmv").orElseThrow().synonyms()).contains("流水额");
    mvc.perform(as(get(EVOLUTION + "/words"), sam))
        .andExpect(jsonPath("$[0].shared").value(true))
        .andExpect(jsonPath("$[0].revocable").value(false));
    mvc.perform(as(post(card + "/revoke"), sam)).andExpect(status().isForbidden());
    mvc.perform(json(post(card + "/revoke"), token("ada"), q("{'note':'叫法变了'}")))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.status").value("REVOKED"));
    ask(alice, session(alice), Map.of("text", "昨天流水额是多少"), "clarification");
  }

  @Test
  void aWarningGoesWithTheFigureEverywhere() throws Exception {
    String alice = token("alice");
    String words = "12 月线下数据不完整";
    Map<String, Object> plain = ask(alice, session(alice), Map.of("text", "上周各渠道GMV"), "answer");
    rule("{'text':'" + words + "','metrics':['gmv'],'level':'WARN'}");

    Map<String, Object> noted = ask(alice, session(alice), Map.of("text", "上周各渠道GMV"), "answer");
    String before = mapper.writeValueAsString(plain);
    String after = mapper.writeValueAsString(noted);
    assertThat(JsonPath.<Object>read(after, "$.result.rows"))
        .isEqualTo(JsonPath.<Object>read(before, "$.result.rows"));
    assertThat(JsonPath.<String>read(after, "$.result.notes[0].text")).isEqualTo(words);
    String csv =
        body(
            as(
                get("/api/v1/results/" + JsonPath.read(after, "$.result.resultId") + "/csv"),
                alice));
    assertThat(csv).endsWith("\n\n注意：" + words + "\n");

    Scope scope = new Scope("t1", "w1", "sam", Set.of(Scope.DATA_STEWARD, "analyst"), Map.of(), 2);
    var run = agent.runSkill("weekly-business-report", Map.of(), scope);
    assertThat(run.report()).isNotNull();
    assertThat(run.report().notes()).contains(words);
  }

  @Test
  void aBlockExplainsItselfAndOffersWhatCanBeAsked() throws Exception {
    String alice = token("alice");
    rule("{'text':'GMV 不支持按渠道查看','metrics':['gmv'],'dimensions':['channel'],'level':'BLOCK'}");
    Map<String, Object> asked =
        ask(alice, session(alice), Map.of("text", "上周各渠道GMV"), "clarification");
    assertThat(asked.get("question")).asString().startsWith("GMV 不支持按渠道查看");
    List<Map<String, String>> options =
        JsonPath.read(mapper.writeValueAsString(asked), "$.options");
    assertThat(options).isNotEmpty();
    ask(alice, session(alice), Map.of("text", options.getFirst().get("value")), "answer");
    mvc.perform(
            json(
                post("/api/v1/query"),
                alice,
                q("{'version':'sq/1','metrics':['gmv'],'dimensions':['channel']}")))
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("USAGE_BLOCKED"));
  }

  @Test
  void rulesAreCheckedAndStayInTheTenant() throws Exception {
    String sam = token("sam");
    for (String bad :
        List.of(
            "{'text':'没有对象','level':'NOTE'}",
            "{'text':'拦截缺少指标','dimensions':['area'],'level':'BLOCK'}",
            "{'text':'指标不存在','metrics':['nope'],'level':'NOTE'}",
            "{'text':'日期反了','metrics':['gmv'],'from':'2026-12-02','to':'2026-12-01','level':'NOTE'}",
            "{'text':' ','metrics':['gmv'],'level':'NOTE'}")) {
      mvc.perform(json(post(RULES), sam, q(bad))).andExpect(status().isBadRequest());
    }
    mvc.perform(
            json(post(RULES), token("alice"), q("{'text':'x','metrics':['gmv'],'level':'NOTE'}")))
        .andExpect(status().isForbidden());
    String id = rule("{'text':'原文','metrics':['gmv'],'level':'NOTE'}");
    mvc.perform(
            json(put(RULES + "/" + id), sam, q("{'text':'改过','metrics':['gmv'],'level':'WARN'}")))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.level").value("WARN"));
    semantics.update(b ->
        b.putRule(
            new UsageRule(
                "theirs",
                "t2",
                "别家的",
                List.of("gmv"),
                List.of(),
                null,
                null,
                UsageRule.Level.NOTE,
                "zoe")));
    assertThat(body(as(get(RULES), sam))).contains("改过").doesNotContain("别家的");
    mvc.perform(as(delete(RULES + "/theirs"), sam)).andExpect(status().isNotFound());
    mvc.perform(as(delete(RULES + "/" + id), sam)).andExpect(status().isNoContent());
    assertThat(semantics.current().rule(id)).isEmpty();
  }

  @Test
  void snapshotsWithoutWordsAreReadAndTheSwitchKeepsNewOnesOut() {
    SemanticModel base = semantics.current();
    semantics.update(
        b -> b.putTerm(new BusinessTerm("c1", "t1", BusinessTerm.Kind.METRIC, "gmv", null, "流水额")));
    SharedSemantics other = new SharedSemantics(base, jdbc, mapper, false);
    other.start();
    assertThat(other.current("t1").metric("gmv").orElseThrow().synonyms()).contains("流水额");
    // 关闭写入开关的实例照常发布其他修改，并原样保留已有用词。
    other.update(b -> b);
    semantics.refresh();
    assertThat(semantics.current().term("c1")).isPresent();
    assertThatThrownBy(() -> other.update(b -> b.removeTerm("c1")))
        .isInstanceOf(BiException.class)
        .hasMessageContaining("尚未启用");

    String payload =
        jdbc.sql("SELECT payload FROM semantic_snapshot WHERE id = 1").query(String.class).single();
    ObjectNode old = (ObjectNode) mapper.readTree(payload);
    old.remove(List.of("terms", "rules"));
    jdbc.sql("UPDATE semantic_snapshot SET payload = ?, revision = revision + 1 WHERE id = 1")
        .param(mapper.writeValueAsString(old))
        .update();
    semantics.refresh();
    assertThat(semantics.current().terms()).isEmpty();
    assertThat(semantics.current().rules()).isEmpty();
    assertThat(semantics.current().metric("gmv")).isPresent();
  }
}
