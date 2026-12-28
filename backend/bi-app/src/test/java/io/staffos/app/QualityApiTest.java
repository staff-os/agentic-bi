package io.staffos.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import io.staffos.agent.AgentService;
import io.staffos.quality.QualityAssessment;
import io.staffos.quality.QualityResult;
import io.staffos.quality.QualityResult.Finding;
import io.staffos.quality.QualityResult.Outcome;
import io.staffos.quality.QualityRule;
import io.staffos.quality.QualityStore;
import io.staffos.query.demo.DemoModel;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;

class QualityApiTest extends ApiTestSupport {
    private static final String URL = "/api/v1/quality/datasets";
    private static final String ONE = URL + "/ds_trade";

    @Autowired JdbcClient jdbc;
    @Autowired QualityStore store;
    @Autowired QualityAssessment.History history;

    @Test
    void cacheHitsReassessCoverageWithoutExposingChecks() throws Exception {
        String sam = token("sam");
        String alice = token("alice");
        String query =
                q(
                        "{'version':'semq/v1','metrics':['gmv'],'time':{'range':{'start':'2026-12-14','end':'2026-12-14'}}}");
        mvc.perform(json(post("/api/v1/query"), alice, query))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.quality.outcome").value("UNCHECKED"));
        String saved = body(json(put(ONE), sam, q("{'enabled':true,'keys':['channel']}")));
        assertThat((Integer) JsonPath.read(saved, "$.ruleRev")).isEqualTo(1);
        assertThat((Integer) JsonPath.read(saved, "$.appliedSeq")).isEqualTo(1);
        String reply =
                mvc.perform(json(post("/api/v1/query"), alice, query))
                        .andExpect(status().isOk())
                        .andExpect(jsonPath("$.cached").value(true))
                        .andExpect(jsonPath("$.quality.outcome").value("FAIL"))
                        .andExpect(jsonPath("$.quality.coverage").value("FULL"))
                        .andReturn()
                        .getResponse()
                        .getContentAsString();
        assertThat(JsonPath.<Object>read(reply, "$.quality").toString())
                .doesNotContain("channel", "keys", "rows", "name");
        mvc.perform(json(post("/api/v1/query"), sam, QueryApiTest.GMV_BY_AREA))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.quality.checkedDays").value(1))
                .andExpect(jsonPath("$.quality.requestedDays").value(7))
                .andExpect(jsonPath("$.quality.coverage").value("PARTIAL"));
        mvc.perform(json(post("/api/v1/query"), alice, query.replace("12-14", "12-13")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.quality.outcome").value("UNKNOWN"))
                .andExpect(jsonPath("$.quality.coverage").value("NONE"));
        body(json(put(ONE), sam, q("{'enabled':false}")));
        mvc.perform(json(post("/api/v1/query"), alice, query))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.quality.outcome").value("UNCHECKED"));
    }

    @Test
    void lateChecksAndChangedRulesDoNotOverrideNewResults() {
        Instant at = Instant.parse("2026-12-15T01:00:00Z");
        LocalDate day = LocalDate.of(2026, 12, 14);
        QualityRule rule = new QualityRule(true, List.of(), List.of("id"), null);
        var first =
                store.save(
                        new QualityStore.Entry("a", "ds_trade", rule, "sam", at, null, 0, 0, null));
        var start = store.begin(first, "r", true, day, null, at).orElseThrow();
        var newer = store.begin(first, "r", true, day, null, at).orElseThrow();
        var failed =
                new QualityResult(
                        at,
                        day,
                        4,
                        List.of(new Finding("keys", "主键", Outcome.FAIL, "重复")),
                        List.of("keys"),
                        null);
        var timeout = new QualityResult(at, day, 0, List.of(), List.of(), "超时");
        assertThat(store.finish(newer, failed, true)).isTrue();
        assertThat(store.finish(start, timeout, true)).isFalse();
        assertThat(store.finish(newer, timeout, true)).isFalse();
        assertThat(store.find("a", "ds_trade").orElseThrow().result()).isEqualTo(failed);
        var another = store.begin(first, "r", true, day, null, at).orElseThrow();
        assertThat(store.finish(another, timeout, true)).isFalse();
        assertThat(store.find("a", "ds_trade").orElseThrow().result().failing())
                .containsExactly("keys");
        // 另一租户共用同名数据集时看不到本租户记录。检查超时也不能沿用上次失败结论。
        assertThat(history.read("b", List.of("ds_trade"), "warehouse", at)).isEmpty();
        assertThat(history.read("a", List.of("ds_trade"), "warehouse", at))
                .singleElement()
                .satisfies(row -> {
                    assertThat(row.reason()).isEqualTo("CHECK_ERROR");
                    assertThat(row.outcome().name()).isEqualTo("UNKNOWN");
                });
        var old = store.begin(first, "r", true, day, null, at).orElseThrow();
        store.save(
                new QualityStore.Entry(
                        "a", "ds_trade", QualityRule.NONE, "sam", at, null, 0, 0, null));
        var third = store.save(first);
        assertThat(third.ruleRev()).isEqualTo(3);
        assertThat(store.finish(old, failed, true)).isFalse();
        assertThat(store.find("a", "ds_trade").orElseThrow().result()).isNull();
        assertThat(store.begin(first, "r", true, day, null, at)).isEmpty();
        var abandoned = store.begin(third, "r", true, day, null, at).orElseThrow();
        store.maintain(at.plusSeconds(601));
        assertThat(store.finish(abandoned, failed, true)).isFalse();
        assertThat(
                        jdbc.sql(
                                        "SELECT COUNT(*) FROM quality_run WHERE tenant='a' AND"
                                                + " applied=TRUE")
                                .query(Long.class)
                                .single())
                .isEqualTo(2);
        store.maintain(at.plusSeconds(91 * 86400L));
        assertThat(
                        jdbc.sql("SELECT COUNT(*) FROM quality_run WHERE tenant='a'")
                                .query(Long.class)
                                .single())
                .isZero();
    }

    @Autowired AgentService agent;

    @Test
    void policiesAreVersionedAndRetainNumbersWithoutAutomaticConclusions() throws Exception {
        String sam = token("sam");
        String ada = token("ada");
        String alice = token("alice");
        String path = ONE + "/policy";
        mvc.perform(json(put(ONE), sam, q("{'enabled':true,'keys':['channel']}")))
                .andExpect(status().isOk());
        String policy =
                q("{'expectedRev':0,'mode':'HOLD_CRITICAL','severityByRule':{'keys':'CRITICAL'}}");
        mvc.perform(as(get(path), alice)).andExpect(status().isForbidden());
        mvc.perform(json(put(path), sam, policy)).andExpect(status().isForbidden());
        mvc.perform(json(put(path), ada, policy))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.rev").value(1));
        mvc.perform(json(put(path), ada, policy)).andExpect(status().isConflict());
        String query =
                q(
                        "{'version':'semq/v1','metrics':['gmv'],'time':{'range':{'start':'2026-12-14','end':'2026-12-14'}}}");
        mvc.perform(json(post("/api/v1/query"), alice, query))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.quality.decision").value("HOLD"))
                .andExpect(jsonPath("$.rows[0].gmv").isNumber());
        mvc.perform(json(post("/api/v1/query"), alice, query.replace("12-14", "12-13")))
                .andExpect(jsonPath("$.quality.decision").value("NOTICE"));
        mvc.perform(
                        json(
                                put(path),
                                ada,
                                q("{'expectedRev':1,'mode':'REQUIRE_FULL','severityByRule':{}}")))
                .andExpect(status().isOk());
        mvc.perform(json(post("/api/v1/query"), alice, query.replace("12-14", "12-13")))
                .andExpect(jsonPath("$.quality.decision").value("HOLD"));
        String alert =
                q(
                        """
                        {'name':'质量限制回归','spec':{'type':'alert','analyze':true,'metric':'gmv','grain':'week','splitBy':'area',
                         'condition':{'kind':'change','compare':'wow','direction':'down','percent':5},
                         'time':'09:00','recipients':['alice'],'channels':['inbox']}}
                        """);
        String id = JsonPath.read(body(json(post("/api/v1/monitor/alerts"), sam, alert)), "$.id");
        try {
            mvc.perform(as(post("/api/v1/monitor/items/" + id + "/run"), sam))
                    .andExpect(jsonPath("$.status").value("TRIGGERED"));
            List<String> warnings =
                    JsonPath.read(
                            body(as(get("/api/v1/inbox?kind=ALERT"), alice)),
                            "$[?(@.itemId=='" + id + "')].body.blocks[*].text");
            assertThat(String.join(" ", warnings)).contains("暂停自动结论").doesNotContain("同期发生");
            assertThat(
                            jdbc.sql("SELECT COUNT(*) FROM alert_incident WHERE item_id=?")
                                    .param(id)
                                    .query(Long.class)
                                    .single())
                    .isZero();
        } finally {
            mvc.perform(as(delete("/api/v1/monitor/items/" + id), sam))
                    .andExpect(status().isNoContent());
        }
        var report =
                agent.runSkill(
                        "weekly-business-report",
                        Map.of("metrics", List.of("gmv")),
                        DemoModel.steward("sam"));
        assertThat(report.quality().held()).isTrue();
        assertThat(report.report().conclusion()).contains("暂停自动结论");
        assertThat(report.report().claims()).allMatch(c -> c.kind().name().equals("FACT"));
    }

    @AfterEach
    void clear() {
        jdbc.sql("DELETE FROM dataset_quality").update();
    }

    @Test
    void aStewardSetsChecksAndIsToldWhenTheyFail() throws Exception {
        String sam = token("sam");
        String before = body(as(get(ONE), sam));
        assertThat((Boolean) JsonPath.read(before, "$.rule.enabled")).isFalse();
        assertThat((List<String>) JsonPath.read(before, "$.fields[*].key")).contains("pay_amount");

        // 渠道在一天内必然重复，用来触发未通过
        String saved =
                body(
                        json(
                                put(ONE),
                                sam,
                                q(
                                        "{'enabled':true,'nulls':[{'field':'pay_amount','maxPercent':1}],"
                                            + "'keys':['channel'],'rowChange':80}")));
        assertThat((Object) JsonPath.read(saved, "$.result.error")).isNull();
        assertThat((String) JsonPath.read(saved, "$.result.day")).isEqualTo("2026-12-14");
        assertThat((List<String>) JsonPath.read(saved, "$.result.failing")).containsExactly("keys");
        assertThat((List<String>) JsonPath.read(saved, "$.result.findings[*].id"))
                .containsExactly("rows", "null:pay_amount", "keys");
        String inbox = body(as(get("/api/v1/inbox?kind=SYSTEM"), sam));
        assertThat(inbox).contains("数据质量检查未通过", "组主键重复");

        String list = body(as(get(URL), sam));
        assertThat((List<String>) JsonPath.read(list, "$[?(@.dataset == 'ds_trade')].outcome"))
                .containsExactly("FAIL");
        assertThat((List<Integer>) JsonPath.read(list, "$[?(@.dataset == 'ds_trade')].failing"))
                .containsExactly(1);
        assertThat(body(as(post(ONE + "/check"), sam))).contains("组主键重复");
        assertThat(body(as(get(ONE), sam))).contains("组主键重复");
    }

    @Test
    void onlyStewardsMaySeeOrChangeChecks() throws Exception {
        String alice = token("alice");
        mvc.perform(as(get(URL), alice)).andExpect(status().isForbidden());
        mvc.perform(as(get(ONE), alice)).andExpect(status().isForbidden());
        mvc.perform(json(put(ONE), alice, q("{'enabled':false}")))
                .andExpect(status().isForbidden());
        mvc.perform(as(post(ONE + "/check"), alice)).andExpect(status().isForbidden());
        mvc.perform(as(get(URL + "/nope"), token("sam"))).andExpect(status().isNotFound());
        mvc.perform(json(put(ONE), token("sam"), q("{'enabled':true}")))
                .andExpect(status().isBadRequest());
    }
}
