package io.staffos.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.util.List;
import org.hamcrest.Matchers;
import org.junit.jupiter.api.Test;

class QueryApiTest extends ApiTestSupport {
    static final String GMV_BY_AREA =
            q(
                    "{'version':'semq/v1','metrics':['gmv'],'dimensions':['area'],"
                            + "'time':{'range':{'relative':'last_n_days','n':7}}}");

    @Test
    void rowPoliciesFollowTheTokenAndSqlIsHiddenFromAnalysts() throws Exception {
        String alice = token("alice");
        String body =
                mvc.perform(json(post("/api/v1/query"), alice, GMV_BY_AREA))
                        .andExpect(status().isOk())
                        .andExpect(jsonPath("$.status").value("ok"))
                        .andExpect(jsonPath("$.sql").value(""))
                        .andReturn()
                        .getResponse()
                        .getContentAsString();
        assertThat(body).doesNotContain("fct_trade_di", "dim_region", "SUM(pay_amount)", "JOIN ");
        assertThat(list(body, "$.rows")).extracting(r -> r.get("area")).containsExactly("华东");

        String all = body(json(post("/api/v1/query"), token("sam"), GMV_BY_AREA));
        assertThat(all).contains("fct_trade_di", "dim_region", "SUM(pay_amount)");
        assertThat(list(all, "$.rows"))
                .extracting(r -> r.get("area"))
                .containsExactlyInAnyOrder("华东", "华南", "华北");
        assertThat((String) JsonPath.read(all, "$.sql")).contains("SELECT");
    }

    @Test
    void protocolErrorsUseStableCodes() throws Exception {
        String alice = token("alice");
        mvc.perform(
                        json(
                                post("/api/v1/query"),
                                alice,
                                q("{'version':'semq/v1','metrics':['gmw']}")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("UNKNOWN_FIELD"));
        mvc.perform(
                        json(
                                post("/api/v1/query"),
                                alice,
                                q("{'version':'semq/v1','metrics':['stock_qty']}")))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("PERMISSION_DENIED"));
        mvc.perform(json(post("/api/v1/query"), alice, "{not json"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void explainShowsCalibersAndResultsBelongToTheirOwner() throws Exception {
        String alice = token("alice");
        mvc.perform(json(post("/api/v1/query/explain"), alice, GMV_BY_AREA))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.fields[0].column").value(""))
                .andExpect(jsonPath("$.fields[0].metricKeys[0]").value("gmv"))
                .andExpect(jsonPath("$.metrics[0].formula").doesNotExist())
                .andExpect(jsonPath("$.calibers[0]").value("gmv@v2"))
                .andExpect(jsonPath("$.sql").doesNotExist());
        String id =
                JsonPath.read(body(json(post("/api/v1/query"), alice, GMV_BY_AREA)), "$.resultId");
        mvc.perform(as(get("/api/v1/results/" + id + "/csv"), alice))
                .andExpect(status().isOk())
                .andExpect(content().string(Matchers.startsWith("area,gmv")));
        mvc.perform(as(get("/api/v1/results/" + id), token("bob")))
                .andExpect(status().isForbidden());
    }

    @Test
    void theSqlGatewayIsForSqlExplorersAndStillAppliesRowPolicies() throws Exception {
        String sql =
                q(
                        "{'sql':'SELECT r.area AS area, COUNT(*) AS n FROM fct_trade_di f JOIN"
                                + " dim_region r ON f.region_code = r.region_code GROUP BY r.area',"
                                + "'dataSource':'warehouse'}");
        mvc.perform(json(post("/api/v1/sql"), token("alice"), sql))
                .andExpect(status().isForbidden());
        mvc.perform(json(post("/api/v1/sql"), token("sam"), sql)).andExpect(status().isOk());
        mvc.perform(
                        json(
                                post("/api/v1/sql"),
                                token("sam"),
                                q("{'sql':'DELETE FROM fct_trade_di','dataSource':'warehouse'}")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("UNSAFE_SQL"));
    }

    @Test
    void theCatalogOnlyListsVisibleDomains() throws Exception {
        String alice = token("alice");
        List<String> keys =
                JsonPath.read(body(as(get("/api/v1/semantic/catalog"), alice)), "$.metrics[*].key");
        assertThat(keys).contains("gmv").doesNotContain("stock_qty");
        List<String> samKeys =
                JsonPath.read(
                        body(as(get("/api/v1/semantic/catalog"), token("sam"))),
                        "$.metrics[*].key");
        assertThat(samKeys).contains("stock_qty");
        mvc.perform(as(get("/api/v1/semantic/search").param("q", "成交额"), alice))
                .andExpect(status().isOk());
        mvc.perform(as(get("/api/v1/semantic/metrics/gmv/impact"), alice))
                .andExpect(status().isForbidden());
    }

    @Test
    void auditRecordsEveryQueryAndIsForStewards() throws Exception {
        String alice = token("alice");
        mvc.perform(json(post("/api/v1/query"), alice, GMV_BY_AREA)).andExpect(status().isOk());
        mvc.perform(as(get("/api/v1/audit"), alice)).andExpect(status().isForbidden());
        List<String> actions =
                JsonPath.read(
                        body(as(get("/api/v1/audit"), token("sam"))),
                        "$[?(@.user == 'alice')].action");
        assertThat(actions).contains("query.execute");
    }

    @Test
    void healthIsOpenAndTheApiIsNot() throws Exception {
        mvc.perform(get("/actuator/health")).andExpect(status().isOk());
        mvc.perform(get("/api/v1/semantic/catalog")).andExpect(status().isUnauthorized());
    }
}
