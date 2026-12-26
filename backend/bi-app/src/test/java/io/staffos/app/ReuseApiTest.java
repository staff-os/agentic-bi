package io.staffos.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import tools.jackson.databind.json.JsonMapper;

class ReuseApiTest extends ApiTestSupport {
    @Autowired JdbcClient jdbc;
    @Autowired JsonMapper jsonMapper;
    private static final String PREVIEW = "/api/v1/reuse/preview";
    private static final String HEADER = "X-BI-Reuse-Preview";
    private static final String SAVE = "/api/v1/monitor/alerts";
    private static final String ALERT =
            q(
                    "{'type':'alert','metric':'gmv','grain':'week','condition':{'kind':'change','compare':'wow','direction':'down','percent':5},'time':'09:00','recipients':['alice'],'channels':['inbox']}");

    private String source(String token) throws Exception {
        String sid =
                JsonPath.read(
                        body(json(post("/api/v1/sessions"), token, q("{'title':'转用'}"))), "$.id");
        mvc.perform(
                        json(
                                post("/api/v1/sessions/" + sid + "/messages"),
                                token,
                                q("{'text':'上周GMV'}")))
                .andExpect(status().isAccepted());
        for (int attempt = 0; attempt < 200; attempt++) {
            var history = list(body(as(get("/api/v1/sessions/" + sid + "/history"), token)), "$");
            for (var e : history) {
                if ("answer".equals(e.get("type"))) {
                    return q(
                            "{'type':'ANSWER','sessionId':'"
                                    + sid
                                    + "','seq':"
                                    + e.get("seq")
                                    + "}");
                }
            }
            Thread.sleep(50);
        }
        throw new AssertionError("Missing source answer");
    }

    @Test
    void alertPreviewEnforcesOwnershipCandidateAndIdempotency() throws Exception {
        var alice = token("alice");
        var bob = token("bob");
        String request =
                q(
                        "{'action':'CREATE_ALERT','source':"
                                + source(alice)
                                + ",'candidate':"
                                + ALERT
                                + "}");
        mvc.perform(json(post(PREVIEW), bob, request)).andExpect(status().isNotFound());
        mvc.perform(json(post(PREVIEW), alice, request.replace("gmv", "order_cnt")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.decision").value("NEW_ONLY"));
        var payload =
                mvc.perform(json(post(PREVIEW), alice, request))
                        .andExpect(status().isOk())
                        .andExpect(jsonPath("$.decision").value("EXACT"))
                        .andReturn()
                        .getResponse()
                        .getContentAsString();
        String key = JsonPath.read(payload, "$.previewId");
        String named = q("{'name':'核对转用','spec':" + ALERT + "}");
        mvc.perform(json(post(SAVE).header(HEADER, key), alice, named.replace("gmv", "order_cnt")))
                .andExpect(status().isConflict());
        mvc.perform(json(post(SAVE).header(HEADER, key), bob, named))
                .andExpect(status().isNotFound());
        String created =
                JsonPath.read(body(json(post(SAVE).header(HEADER, key), alice, named)), "$.id");
        String retried =
                JsonPath.read(body(json(post(SAVE).header(HEADER, key), alice, named)), "$.id");
        assertThat(retried).isEqualTo(created);
    }

    @Test
    void dashboardCannotReuseAnExpiredOrModifiedPreview() throws Exception {
        var alice = token("alice");
        String answer = source(alice);
        String session = JsonPath.read(answer, "$.sessionId");
        String history = body(as(get("/api/v1/sessions/" + session + "/history"), alice));
        Object query =
                list(history, "$").stream()
                        .filter(e -> "answer".equals(e.get("type")))
                        .map(e -> ((java.util.Map<?, ?>) e.get("payload")).get("query"))
                        .findFirst()
                        .orElseThrow();
        String widget =
                q("{'id':'new','kind':'table','title':'口径保护','query':")
                        + jsonMapper.writeValueAsString(query)
                        + "}";
        String request =
                q("{'action':'ADD_WIDGET','source':" + answer + ",'candidate':") + widget + "}";
        String draft =
                JsonPath.read(
                        body(json(post("/api/v1/dashboards"), alice, q("{'title':'复用校验'}"))),
                        "$.id");
        String path = "/api/v1/dashboards/" + draft + "/widgets";
        String expired = JsonPath.read(body(json(post(PREVIEW), alice, request)), "$.previewId");
        jdbc.sql("UPDATE answer_reuse SET expires_at=? WHERE id=?")
                .params(java.sql.Timestamp.from(java.time.Instant.EPOCH), expired)
                .update();
        mvc.perform(json(post(path).header(HEADER, expired), alice, widget))
                .andExpect(status().isConflict());
        String valid = JsonPath.read(body(json(post(PREVIEW), alice, request)), "$.previewId");
        mvc.perform(
                        json(
                                post(path).header(HEADER, valid),
                                alice,
                                widget.replace("gmv", "order_cnt")))
                .andExpect(status().isConflict());
        for (int attempt = 0; attempt < 2; attempt++) {
            mvc.perform(json(post(path).header(HEADER, valid), alice, widget))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.draft.widgets.length()").value(1));
        }
    }
}
