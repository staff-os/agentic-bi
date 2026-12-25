package io.staffos.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;

class QualityApiTest extends ApiTestSupport {
    private static final String URL = "/api/v1/quality/datasets";
    private static final String ONE = URL + "/ds_trade";

    @Autowired JdbcClient jdbc;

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
