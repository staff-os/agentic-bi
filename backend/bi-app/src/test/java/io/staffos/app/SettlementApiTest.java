package io.staffos.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import io.staffos.app.store.JdbcProposalStore;
import io.staffos.evolution.CardStatus;
import io.staffos.evolution.SettlementCard;
import io.staffos.freshness.JoinKeys;
import io.staffos.metrics.MetricChangeStore;
import io.staffos.semantic.service.SemanticRepository;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.TestPropertySource;
import tools.jackson.databind.json.JsonMapper;

/** 沉淀卡片的落库、来源、评审转交与关联键提醒，使用独立元数据库。 */
@TestPropertySource(
    properties =
        "spring.datasource.url=jdbc:h2:mem:settlement;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH;DB_CLOSE_DELAY=-1")
class SettlementApiTest extends ApiTestSupport {
  private static final String CARDS = "/api/v1/evolution/cards";
  @Autowired JdbcProposalStore store;
  @Autowired JdbcClient jdbc;
  @Autowired JsonMapper mapper;
  @Autowired MetricChangeStore changes;
  @Autowired SemanticRepository semantics;
  @Autowired JoinKeys joinKeys;

  private String say(String token, String text) throws Exception {
    String sid =
        JsonPath.read(body(json(post("/api/v1/sessions"), token, q("{'title':'沉淀'}"))), "$.id");
    mvc.perform(
            json(
                post("/api/v1/sessions/" + sid + "/messages"),
                token,
                mapper.writeValueAsString(Map.of("text", text))))
        .andExpect(status().isAccepted());
    return sid;
  }

  private List<Map<String, Object>> events(String token, String sid, String type) throws Exception {
    long deadline = System.nanoTime() + Duration.ofSeconds(60).toNanos();
    while (System.nanoTime() < deadline) {
      String history = body(as(get("/api/v1/sessions/" + sid + "/history"), token));
      if (!list(history, "$[?(@.type == 'turn_done')]").isEmpty()) {
        return list(history, "$[?(@.type == '" + type + "')]");
      }
      Thread.sleep(50);
    }
    throw new AssertionError("Turn did not finish");
  }

  private Map<String, Object> card(String token, String title) throws Exception {
    return list(body(as(get(CARDS), token)), "$[*]").stream()
        .filter(c -> String.valueOf(c.get("title")).contains(title))
        .findFirst()
        .orElseThrow();
  }

  @Test
  void cardsAreStoredOnceAndForgetDeletedConversations() throws Exception {
    String alice = token("alice");
    String bob = token("bob");
    String sam = token("sam");
    String first = say(alice, "渠道就是直播");
    String second = say(bob, "渠道就是直播");
    List<Map<String, Object>> told = events(bob, second, "settlement_proposed");
    assertThat(told).hasSize(1);
    assertThat(told.toString()).doesNotContain("alice");
    events(alice, first, "turn_done");

    Map<String, Object> c = card(sam, "渠道");
    assertThat(c).containsEntry("people", 2).containsEntry("times", 2);
    String id = String.valueOf(c.get("id"));
    mvc.perform(json(post(CARDS + "/" + id + "/confirm"), sam, q("{'note':'确认'}")))
        .andExpect(status().isConflict());
    SettlementCard stored = store.find(id).orElseThrow();
    assertThat(stored.check()).isNotNull();
    assertThat(stored.check().blockers()).isNotEmpty();

    // 两位管理员基于同一份内容处理时，只有先提交的生效。
    SettlementCard no =
        new SettlementCard(
            stored.id(),
            stored.type(),
            stored.title(),
            stored.proposal(),
            stored.evidence(),
            stored.people(),
            stored.times(),
            stored.proposedBy(),
            CardStatus.REJECTED,
            null,
            stored.check(),
            "sam",
            "不对",
            stored.createdAt(),
            stored.updatedAt().plusSeconds(1),
            stored.tenant());
    assertThat(store.update(no, stored)).isTrue();
    assertThat(store.update(no, stored)).isFalse();

    mvc.perform(as(delete("/api/v1/sessions/" + first), alice)).andExpect(status().isNoContent());
    mvc.perform(as(delete("/api/v1/sessions/" + second), bob)).andExpect(status().isNoContent());
    assertThat(store.find(id).orElseThrow().evidence()).isNull();
  }

  @Test
  void aCaliberCardNeedsTwoPeople() throws Exception {
    String sam = token("sam");
    String ada = token("ada");
    events(sam, say(sam, "以后GMV都不含线下渠道"), "turn_done");
    String id = String.valueOf(card(sam, "GMV").get("id"));
    String handed = body(as(post(CARDS + "/" + id + "/confirm"), sam));
    assertThat((String) JsonPath.read(handed, "$.status")).isEqualTo("VERIFYING");
    String caliber = JsonPath.read(handed, "$.caliber");
    assertThat(caliber).isEqualTo("gmv@v3");
    assertThat(changes.change(caliber).orElseThrow().definition().filters())
        .anySatisfy(f -> assertThat(f.values()).containsExactly("线下"));
    assertThat(semantics.current().metric("gmv").orElseThrow().defaultCaliber())
        .isEqualTo("gmv@v2");

    String change = "/api/v1/metrics/gmv/changes/3";
    body(json(post(change + "/replay"), sam, q("{'dimension':'channel'}")));
    mvc.perform(as(post(change + "/submit"), sam)).andExpect(status().isOk());
    mvc.perform(as(post(change + "/approve"), sam)).andExpect(status().isForbidden());
    mvc.perform(json(post(change + "/approve"), ada, q("{'comment':'同意'}")))
        .andExpect(status().isOk());
    assertThat(card(sam, "GMV")).containsEntry("status", "ACTIVE");
    assertThat(events(sam, say(sam, "以后GMV都不含线下渠道"), "settlement_proposed")).isEmpty();
  }

  @Test
  void ratingsRememberTheSemanticVersion() throws Exception {
    String alice = token("alice");
    String sid = say(alice, "昨天GMV");
    Map<String, Object> answer = events(alice, sid, "answer").getFirst();
    Number version = (Number) ((Map<?, ?>) answer.get("payload")).get("modelVersion");
    assertThat(version).isNotNull();
    mvc.perform(
            json(
                put("/api/v1/sessions/" + sid + "/answers/" + answer.get("seq") + "/feedback"),
                alice,
                q("{'rating':'up'}")))
        .andExpect(status().is2xxSuccessful());
    assertThat(
            jdbc.sql("SELECT model_version FROM answer_feedback WHERE session_id = ?")
                .param(sid)
                .query(Long.class)
                .single())
        .isEqualTo(version.longValue());
  }

  @Test
  void joinKeyChecksAreStored() {
    joinKeys.tick();
    assertThat(
            jdbc.sql("SELECT repeated FROM dataset_join_key WHERE dataset = 'ds_trade'")
                .query(String.class)
                .single())
        .isEmpty();
    assertThat(joinKeys.tick()).isZero();
  }
}
