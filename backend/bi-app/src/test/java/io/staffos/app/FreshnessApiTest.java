package io.staffos.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.util.List;
import org.junit.jupiter.api.Test;

class FreshnessApiTest extends ApiTestSupport {
    private static final String GMV =
            "{'version':'semq/v1','metrics':['gmv'],'time':{'range':{'relative':'last_week'}}}";

    @Test
    void stewardsCheckAndNotifyAndEveryoneSeesTheDates() throws Exception {
        String sam = token("sam");
        String checked = body(as(post("/api/v1/freshness/datasets/ds_trade/check"), sam));
        assertThat((String) JsonPath.read(checked, "$.status")).isEqualTo("FRESH");
        assertThat((String) JsonPath.read(checked, "$.latest")).isEqualTo("2026-12-14");
        assertThat((String) JsonPath.read(checked, "$.rule")).isEqualTo("T+1 06:00");

        String alice = token("alice");
        List<String> keys =
                JsonPath.read(body(as(get("/api/v1/freshness/datasets"), alice)), "$[*].dataset");
        assertThat(keys).contains("ds_trade", "ds_inventory");
        mvc.perform(as(post("/api/v1/freshness/datasets/ds_trade/check"), alice))
                .andExpect(status().isForbidden());
        mvc.perform(as(post("/api/v1/freshness/datasets/ds_trade/updated"), alice))
                .andExpect(status().isForbidden());

        String updated = body(as(post("/api/v1/freshness/datasets/ds_trade/updated"), sam));
        assertThat((String) JsonPath.read(updated, "$.notifiedAt")).isNotBlank();
        assertThat(
                        (String)
                                JsonPath.read(
                                        body(as(get("/api/v1/freshness/datasets/ds_trade"), alice)),
                                        "$.status"))
                .isEqualTo("FRESH");
        mvc.perform(as(get("/api/v1/freshness/datasets/nope"), alice))
                .andExpect(status().isNotFound());

        String result = body(json(post("/api/v1/query"), alice, q(GMV)));
        assertThat((List<String>) JsonPath.read(result, "$.freshness[*].dataset"))
                .contains("ds_trade");
        assertThat((List<String>) JsonPath.read(result, "$.freshness[*].latest"))
                .contains("2026-12-14");
    }

    @Test
    void builtInSourcesHaveNoSyncSchedule() throws Exception {
        String sam = token("sam");
        String s = body(as(get("/api/v1/datasources/warehouse/sync-schedule"), sam));
        assertThat((Boolean) JsonPath.read(s, "$.available")).isFalse();
        mvc.perform(
                        json(
                                put("/api/v1/datasources/warehouse/sync-schedule"),
                                sam,
                                q("{'enabled':true,'time':'03:00'}")))
                .andExpect(status().isConflict());
        mvc.perform(as(get("/api/v1/datasources/warehouse/sync-schedule"), token("alice")))
                .andExpect(status().isForbidden());
    }
}
