package io.staffos.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import io.staffos.app.store.JdbcSettlementCardStore;
import io.staffos.app.store.SharedSemantics;
import io.staffos.evolution.CardStatus;
import io.staffos.evolution.SettlementCard;
import io.staffos.metrics.CaliberChange;
import io.staffos.metrics.MetricChangeStore;
import java.time.Clock;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.TestPropertySource;

/** 沉淀卡片落库，口径修改须由另一位数据管理员在指标评审中批准。使用独立元数据库，不影响其他测试的口径。 */
@TestPropertySource(
        properties =
                "spring.datasource.url=jdbc:h2:mem:settlementCards;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH;DB_CLOSE_DELAY=-1")
class SettlementCardApiTest extends ApiTestSupport {
    private static final String CARDS = "/api/v1/evolution/cards";

    @Autowired JdbcClient db;
    @Autowired MetricChangeStore changes;
    @Autowired SharedSemantics semantics;
    @Autowired Clock clock;

    private String session(String token) throws Exception {
        return JsonPath.read(body(json(post("/api/v1/sessions"), token, "{}")), "$.id");
    }

    private String propose(String token, String session, String text) throws Exception {
        mvc.perform(
                        json(
                                post("/api/v1/sessions/" + session + "/messages"),
                                token,
                                q("{'text':'" + text + "'}")))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.settlementCards").value(1));
        List<String> ids = JsonPath.read(body(as(get(CARDS), token("sam"))), "$[*].id");
        return ids.getLast();
    }

    private String card(String token, String id) throws Exception {
        List<String> found = JsonPath.read(body(as(get(CARDS), token)), "$[?(@.id=='" + id + "')]");
        assertThat(found).hasSize(1);
        return tools.jackson.databind.json.JsonMapper.builder()
                .build()
                .writeValueAsString(found.getFirst());
    }

    private String currentGmv(String token) throws Exception {
        return JsonPath.read(body(as(get("/api/v1/metrics/gmv"), token)), "$.current.caliberId");
    }

    @Test
    void aCaliberFromConversationNeedsASecondSteward() throws Exception {
        String alice = token("alice");
        String sam = token("sam");
        String ada = token("ada");
        String before = currentGmv(sam);
        String id = propose(alice, session(alice), "以后GMV都不含线下渠道");

        String confirmed = body(as(post(CARDS + "/" + id + "/confirm"), sam));
        assertThat((String) JsonPath.read(confirmed, "$.status")).isEqualTo("VERIFYING");
        String caliber = JsonPath.read(confirmed, "$.caliber");
        List<String> queue =
                JsonPath.read(body(as(get("/api/v1/metrics/reviews"), ada)), "$[*].caliberId");
        assertThat(queue).containsExactly(caliber);

        // 提交人不能自己批准，两个入口都一样。
        mvc.perform(as(post(CARDS + "/" + id + "/activate"), sam))
                .andExpect(status().isForbidden());
        String version = caliber.substring(caliber.lastIndexOf('v') + 1);
        mvc.perform(as(post("/api/v1/metrics/gmv/changes/" + version + "/approve"), sam))
                .andExpect(status().isForbidden());
        mvc.perform(as(post(CARDS + "/" + id + "/activate"), alice))
                .andExpect(status().isForbidden());
        assertThat(currentGmv(sam)).isEqualTo(before);

        // 库中的卡片在重启后原样读回。
        SettlementCard stored = new JdbcSettlementCardStore(db).list("t1").getLast();
        assertThat(stored.id()).isEqualTo(id);
        assertThat(stored.status()).isEqualTo(CardStatus.VERIFYING);
        assertThat(stored.confirmedBy()).isEqualTo("sam");
        assertThat(stored.proposal()).containsEntry("metric", "gmv").containsEntry("value", "线下");
        assertThat(stored.replay().rows()).isNotEmpty();
        assertThat(stored.replay().incomplete()).isEmpty();

        // 升级前保存的回放没有 incomplete，仍能读取。
        String saved =
                db.sql("SELECT replay FROM settlement_card WHERE id = ?")
                        .param(id)
                        .query(String.class)
                        .single();
        String old = saved.replaceFirst(",?\"incomplete\":\\[]", "");
        assertThat(old).isNotEqualTo(saved);
        db.sql("UPDATE settlement_card SET replay = ? WHERE id = ?").params(old, id).update();
        assertThat(new JdbcSettlementCardStore(db).list("t1").getLast().replay())
                .isEqualTo(stored.replay());

        mvc.perform(as(post(CARDS + "/" + id + "/activate"), ada))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ACTIVE"));
        assertThat(currentGmv(sam)).isEqualTo(caliber);
        // 卡片没有填写生效日期，取批准当天。
        assertThat(semantics.current().caliber(caliber).orElseThrow().effectiveFrom())
                .isEqualTo(java.time.LocalDate.now(clock));

        // 在指标详情回滚后，卡片同步显示。
        mvc.perform(json(post("/api/v1/metrics/gmv/rollback"), sam, q("{'reason':'测试完毕'}")))
                .andExpect(status().isOk());
        assertThat((String) JsonPath.read(card(sam, id), "$.status")).isEqualTo("ROLLED_BACK");
        assertThat(currentGmv(sam)).isEqualTo(before);
    }

    @Test
    void aFailedSubmissionLeavesTheCardPending() throws Exception {
        String alice = token("alice");
        String sam = token("sam");
        String first = propose(alice, session(alice), "以后订单量都不含线下渠道");
        String second = propose(alice, session(alice), "以后订单量都不含直播渠道");
        mvc.perform(as(post(CARDS + "/" + first + "/confirm"), sam)).andExpect(status().isOk());
        // 同一指标只能有一个进行中的口径修改。
        mvc.perform(as(post(CARDS + "/" + second + "/confirm"), sam))
                .andExpect(status().isConflict());
        assertThat((String) JsonPath.read(card(sam, second), "$.status")).isEqualTo("PENDING");

        // 评审人驳回后退回草稿，不会生效。
        String caliber = JsonPath.read(card(sam, first), "$.caliber");
        String version = caliber.substring(caliber.lastIndexOf('v') + 1);
        mvc.perform(
                        json(
                                post("/api/v1/metrics/order_cnt/changes/" + version + "/reject"),
                                token("ada"),
                                q("{'comment':'线下也要算'}")))
                .andExpect(status().isOk());
        assertThat((String) JsonPath.read(card(sam, first), "$.status")).isEqualTo("DRAFT");

        // 原样重新提交仍可从卡片批准；改过内容后只能在指标评审中处理。
        String change = "/api/v1/metrics/order_cnt/changes/" + version;
        mvc.perform(as(post(change + "/submit"), sam)).andExpect(status().isOk());
        assertThat((String) JsonPath.read(card(sam, first), "$.status")).isEqualTo("VERIFYING");
        mvc.perform(as(post(change + "/withdraw"), sam)).andExpect(status().isOk());
        var mapper = tools.jackson.databind.json.JsonMapper.builder().build();
        var definition =
                (tools.jackson.databind.node.ObjectNode)
                        mapper.readTree(
                                mapper.writeValueAsString(
                                        changes.change(caliber).get().definition()));
        var filters = (tools.jackson.databind.node.ArrayNode) definition.get("filters");
        ((tools.jackson.databind.node.ObjectNode) filters.get(filters.size() - 1))
                .putArray("values")
                .add("直播");
        mvc.perform(
                        json(
                                put(change),
                                sam,
                                "{\"definition\":" + definition + ",\"reason\":\"改为剔除直播\"}"))
                .andExpect(status().isOk());
        mvc.perform(as(post(change + "/submit"), sam)).andExpect(status().isOk());
        assertThat((String) JsonPath.read(card(sam, first), "$.status")).isEqualTo("REVISED");
        mvc.perform(as(post(CARDS + "/" + first + "/activate"), token("ada")))
                .andExpect(status().isConflict());
        assertThat(changes.change(caliber).get().status()).isEqualTo(CaliberChange.Status.REVIEW);
    }

    @Test
    void deletingTheConversationDropsTheUsersWords() throws Exception {
        String alice = token("alice");
        String sam = token("sam");
        String session = session(alice);
        String id = propose(alice, session, "华南一区就是华南");
        assertThat((String) JsonPath.read(card(sam, id), "$.evidence")).contains("华南一区");
        mvc.perform(as(delete("/api/v1/sessions/" + session), alice))
                .andExpect(status().isNoContent());
        assertThat((String) JsonPath.read(card(sam, id), "$.evidence")).isEmpty();
        mvc.perform(as(post(CARDS + "/" + id + "/confirm"), sam))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ACTIVE"));
    }
}
