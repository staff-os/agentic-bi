package io.staffos.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import io.staffos.app.diagnostics.Diagnostics;
import io.staffos.common.BiException;
import io.staffos.common.OperationContext;
import io.staffos.common.Scope;
import java.time.Duration;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

class DiagnosticApiTest extends ApiTestSupport {
    private static final String ROOT = "/api/v1/diagnostics/operations/";
    @Autowired Diagnostics diagnostics;

    private String ask(String url, String token, String question) throws Exception {
        var response =
                mvc.perform(json(post(url + "/messages"), token, q("{'text':'" + question + "'}")))
                        .andExpect(status().isAccepted())
                        .andReturn()
                        .getResponse();
        String id = response.getHeader("X-Operation-Id");
        assertThat(id).isEqualTo(UUID.fromString(id).toString());
        assertThat(response.getContentAsString()).contains(id);
        assertThat(OperationContext.current()).isNull();
        return id;
    }

    private long done(String url, String token, String id) throws Exception {
        long end = System.nanoTime() + Duration.ofSeconds(25).toNanos();
        while (System.nanoTime() < end) {
            var history = list(body(as(get(url + "/history"), token)), "$");
            var turn = history.stream().filter(e -> id.equals(e.get("operationId"))).toList();
            if (!turn.isEmpty() && "turn_done".equals(turn.getLast().get("type"))) {
                assertThat(turn.stream().map(e -> e.get("type")))
                        .containsOnlyOnce("user_message", "turn_done");
                return ((Number) turn.getLast().get("seq")).longValue();
            }
            Thread.sleep(80);
        }
        throw new AssertionError("未收到终态");
    }

    @Test
    void linksOnlyOwnTerminalAndNeverExposesPayload() throws Exception {
        var alice = token("alice");
        var admin = token("ada");
        String sid = JsonPath.read(body(json(post("/api/v1/sessions"), alice, "{}")), "$.id");
        String url = "/api/v1/sessions/" + sid;
        String id = ask(url, alice, "上周各大区GMV");
        long seq = done(url, alice, id);
        String path = ROOT + id;
        String view = body(as(get(path), admin));
        assertThat(view)
                .contains("COMPLETED", "DATA", "SAVED", "PERSIST", "DISPATCH")
                .doesNotContain(
                        "上周", "GMV", "alice", sid, "ds_trade", "warehouse", "sql", "resultId");
        mvc.perform(as(get(path), token("bob"))).andExpect(status().isNotFound());
        var other = new Scope("t2", "w1", "alice", Set.of("admin"), Map.of(), 3);
        assertThatThrownBy(() -> diagnostics.read(other, id)).isInstanceOf(BiException.class);
        String receipt = path + "/receipt";
        String ack =
                q("{'seq':" + seq + ",'kind':'rendered','mode':'live','firstMs':23,'renderMs':31}");
        mvc.perform(json(post(receipt), admin, ack)).andExpect(status().isNotFound());
        mvc.perform(json(post(receipt), alice, ack.replace(":" + seq + ",", ":1,")))
                .andExpect(status().isNotFound());
        mvc.perform(json(post(receipt), alice, ack.replace("live", "history")))
                .andExpect(status().isBadRequest());
        mvc.perform(json(post(receipt), alice, ack.replace("rendered", "received")))
                .andExpect(status().isNoContent());
        assertThat(body(as(get(path), alice))).contains("RECEIVED");
        mvc.perform(json(post(receipt), alice, ack)).andExpect(status().isNoContent());
        mvc.perform(json(post(receipt), alice, ack.replace("31", "541")))
                .andExpect(status().isNoContent());
        mvc.perform(json(post(receipt), alice, ack.replace("rendered", "failed")))
                .andExpect(status().isNoContent());
        assertThat(body(as(get(path), alice)))
                .contains("RENDERED", "\"renderMs\":31", "\"firstMs\":23");
        String next = ask(url, alice, "你好");
        assertThat(next).isNotEqualTo(id);
        done(url, alice, next);
        assertThat(body(as(get(ROOT + next), alice))).contains("DIALOGUE").doesNotContain(id);
        mvc.perform(as(delete(url), alice)).andExpect(status().isNoContent());
        mvc.perform(as(get(path), admin)).andExpect(status().isNotFound());
        mvc.perform(json(post(receipt), alice, ack)).andExpect(status().isNotFound());
    }

    @Test
    void rejectsBeforeAcceptingAndOnlyStoresBoundedReasons() throws Exception {
        var user = token("alice");
        var r =
                mvc.perform(json(post("/api/v1/sessions/missing/messages"), user, q("{'text':''}")))
                        .andExpect(status().isBadRequest())
                        .andReturn()
                        .getResponse();
        String id = r.getHeader("X-Operation-Id");
        assertThat(id).isNotBlank();
        var scope = new Scope("t1", "w1", "alice", Set.of("analyst"), Map.of(), 1);
        var diag = diagnostics.read(scope, id);
        assertThat(diag.status()).isEqualTo("REJECTED");
        assertThat(diag.reason()).isEqualTo("INVALID_REQUEST");
        assertThat(body(as(get(ROOT + id), user))).contains("REJECTED", "INVALID_REQUEST");
    }

    @Test
    void acceptedOperationIsImmediatelyReadableBeforeTurnCompletes() throws Exception {
        var alice = token("alice");
        String sid = JsonPath.read(body(json(post("/api/v1/sessions"), alice, "{}")), "$.id");
        String url = "/api/v1/sessions/" + sid;
        String id = ask(url, alice, "上周各大区GMV");
        String immediate = body(as(get(ROOT + id), alice));
        assertThat(immediate).contains(id);
        assertThat((String) JsonPath.read(immediate, "$.status")).isIn("RUNNING", "COMPLETED");
        done(url, alice, id);
    }
}
