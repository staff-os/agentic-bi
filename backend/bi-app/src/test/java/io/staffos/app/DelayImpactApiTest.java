package io.staffos.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;

class DelayImpactApiTest extends ApiTestSupport {
    private static final String IMPACT = "/api/v1/freshness/datasets/%s/impact";

    @Test
    void aDatasetListsItsMetricsBoardsAndRunsStillToCome() throws Exception {
        String alice = token("alice");
        String ada = token("ada");
        String board =
                JsonPath.read(
                        body(json(post("/api/v1/dashboards"), alice, q("{'title':'延迟影响看板'}"))),
                        "$.id");
        String boardUrl = "/api/v1/dashboards/" + board;
        String subscription = null;
        String alert = null;
        try {
            String view =
                    body(
                            json(
                                    post(boardUrl + "/widgets"),
                                    alice,
                                    q(
                                            "{'kind':'kpi','query':{'version':'semq/v1','metrics':['gmv'],'time':{'range':{'relative':'last_week'}}}}")));
            int version = JsonPath.read(view, "$.version");
            body(as(post(boardUrl + "/publish?version=" + version), alice));
            subscription =
                    item(
                            alice,
                            "subscriptions",
                            "{'name':'延迟影响订阅','spec':{'type':'subscription','dashboard':'"
                                    + board
                                    + "','cadence':{'every':'day','time':'09:00'},'recipients':['alice'],'channels':['inbox'],"
                                    + "'readiness':{'wait':true,'maxHours':2,'onTimeout':'skip'}}}");
            alert =
                    item(
                            alice,
                            "alerts",
                            "{'name':'延迟影响告警','spec':{'type':'alert','metric':'gmv','grain':'day',"
                                + "'condition':{'kind':'change','compare':'wow','direction':'down','percent':5},"
                                + "'time':'09:30','recipients':['alice'],'channels':['inbox'],"
                                + "'readiness':{'wait':false}}}");

            String all = body(as(get(IMPACT.formatted("ds_trade")), ada));
            assertThat((String) JsonPath.read(all, "$.dataset.dataset")).isEqualTo("ds_trade");
            assertThat((List<String>) JsonPath.read(all, "$.metrics[*].key")).contains("gmv");
            assertThat((List<String>) JsonPath.read(all, "$.metrics[*].key"))
                    .doesNotContain("stock_qty");
            assertThat((List<String>) JsonPath.read(all, "$.dashboards[*].key")).contains(board);
            String held = "$.runs[?(@.id == '" + subscription + "')]";
            assertThat((List<String>) JsonPath.read(all, held + ".kind"))
                    .containsExactly("subscription");
            assertThat((List<String>) JsonPath.read(all, held + ".whenLate"))
                    .containsExactly("WAIT_THEN_SKIP");
            Instant next =
                    Instant.parse(JsonPath.<List<String>>read(all, held + ".next").getFirst());
            Instant until =
                    Instant.parse(JsonPath.<List<String>>read(all, held + ".waitUntil").getFirst());
            assertThat(Duration.between(next, until)).isEqualTo(Duration.ofHours(2));
            assertThat(
                            (List<String>)
                                    JsonPath.read(
                                            all, "$.runs[?(@.id == '" + alert + "')].whenLate"))
                    .containsExactly("SEND");
            List<String> times = JsonPath.read(all, "$.runs[*].next");
            assertThat(times.stream().map(Instant::parse).toList()).isSorted();

            // 其他人的订阅和告警只有管理员能看到
            assertThat(body(as(get(IMPACT.formatted("ds_trade")), token("sam"))))
                    .doesNotContain("延迟影响订阅", "延迟影响告警");
            // 另一份数据不受影响
            assertThat(body(as(get(IMPACT.formatted("ds_inventory")), ada)))
                    .contains("stock_qty")
                    .doesNotContain("延迟影响订阅", "延迟影响告警", "延迟影响看板");

            // 停用后不再是待发
            body(
                    json(
                            put("/api/v1/monitor/items/" + alert + "/enabled"),
                            alice,
                            q("{'enabled':false}")));
            assertThat(body(as(get(IMPACT.formatted("ds_trade")), ada))).doesNotContain("延迟影响告警");
        } finally {
            for (String id : new String[] {subscription, alert}) {
                if (id != null) {
                    mvc.perform(as(delete("/api/v1/monitor/items/" + id), alice));
                }
            }
            mvc.perform(as(delete(boardUrl), alice));
        }
    }

    @Test
    void onlyStewardsReadIt() throws Exception {
        mvc.perform(as(get(IMPACT.formatted("ds_trade")), token("alice")))
                .andExpect(status().isForbidden());
        mvc.perform(as(get(IMPACT.formatted("nope")), token("sam")))
                .andExpect(status().isNotFound());
    }

    private String item(String who, String path, String spec) throws Exception {
        return JsonPath.read(body(json(post("/api/v1/monitor/" + path), who, q(spec))), "$.id");
    }
}
