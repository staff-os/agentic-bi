package io.staffos.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Self-service analysis over HTTP. Analyses created here are deleted before the test ends. */
class AnalysisApiTest extends ApiTestSupport {

    private static final String BY_AREA =
            "{'metrics':['gmv'],'rows':['area'],'time':{'range':{'relative':'last_week'}},"
                    + "'limit':100,'total':true,'chart':'bar'}";

    @Test
    void theWorkbenchRunsLayoutsUnderEachViewersPermissions() throws Exception {
        String alice = token("alice");
        String bob = token("bob");

        String fields = body(as(get("/api/v1/analysis/fields"), alice));
        List<String> metrics = JsonPath.read(fields, "$.metrics[*].key");
        assertThat(metrics).contains("gmv", "pay_cvr").doesNotContain("stock_qty");
        List<String> grains = JsonPath.read(fields, "$.grains");
        assertThat(grains).contains("week", "month");

        String run = body(json(post("/api/v1/analysis/run"), alice, q(BY_AREA)));
        List<String> areas = JsonPath.read(run, "$.result.rows[*].area");
        assertThat(areas).containsExactly("华东");
        assertThat((String) JsonPath.read(run, "$.query.metrics[0].metric")).isEqualTo("gmv");
        assertThat((String) JsonPath.read(run, "$.result.sql")).as("no SQL for analysts").isEmpty();
        List<String> fresh = JsonPath.read(run, "$.result.freshness[*].dataset");
        assertThat(fresh).as("data freshness like 问数").containsExactly("ds_trade");
        List<String> bobs =
                JsonPath.read(
                        body(json(post("/api/v1/analysis/run"), bob, q(BY_AREA))),
                        "$.result.rows[*].area");
        assertThat(bobs).containsExactly("华南");
        String sam = body(json(post("/api/v1/analysis/run"), token("sam"), q(BY_AREA)));
        assertThat((String) JsonPath.read(sam, "$.result.sql")).contains("SELECT");

        String bad = "{'metrics':['gmv'],'rows':['category'],'limit':100}";
        mvc.perform(json(post("/api/v1/analysis/run"), token("ada"), q(bad)))
                .andExpect(status().isBadRequest());

        List<String> values =
                JsonPath.read(body(as(get("/api/v1/analysis/dimensions/area/values"), alice)), "$");
        assertThat(values).containsExactly("华东");

        String opened =
                body(
                        json(
                                post("/api/v1/analysis/from-query"),
                                alice,
                                q(
                                        "{'version':'semq/v1','metrics':[{'metric':'gmv'}],'dimensions':[{'dimension':'channel'}],"
                                            + "'filters':{'field':'area','op':'eq','value':'华东'},"
                                            + "'time':{'range':{'relative':'last_week'}}}")));
        List<String> openedRows = JsonPath.read(opened, "$.layout.rows");
        assertThat(openedRows).containsExactly("channel");
        List<String> openedValues = JsonPath.read(opened, "$.layout.filters[0].values");
        assertThat(openedValues).containsExactly("华东");
    }

    @Test
    void resultsExportWithLabelsAsExcelOrCsv() throws Exception {
        String alice = token("alice");
        var xlsx =
                mvc.perform(json(post("/api/v1/analysis/export?title=各大区"), alice, q(BY_AREA)))
                        .andExpect(status().isOk())
                        .andReturn()
                        .getResponse();
        assertThat(xlsx.getContentType()).contains("spreadsheetml");
        assertThat(xlsx.getContentAsByteArray()).startsWith((byte) 'P', (byte) 'K');
        assertThat(xlsx.getHeader("Content-Disposition")).contains(".xlsx");

        String csv =
                new String(
                        mvc.perform(
                                        json(
                                                post("/api/v1/analysis/export?format=csv"),
                                                alice,
                                                q(BY_AREA)))
                                .andExpect(status().isOk())
                                .andReturn()
                                .getResponse()
                                .getContentAsByteArray(),
                        StandardCharsets.UTF_8);
        assertThat(csv).contains("大区,GMV（CNY）").contains("华东").contains("合计").doesNotContain("华南");
    }

    @Test
    void analysesAreSavedSharedOpenedAndKeptOutOfOthersHands() throws Exception {
        String alice = token("alice");
        String bob = token("bob");
        String guest = token("guest");
        String save =
                "{'title':'API 各大区GMV','description':'周会','layout':" + BY_AREA + ",'shared':false}";

        mvc.perform(json(post("/api/v1/analyses"), guest, q(save)))
                .andExpect(status().isForbidden());
        String created =
                mvc.perform(json(post("/api/v1/analyses"), alice, q(save)))
                        .andExpect(status().isCreated())
                        .andReturn()
                        .getResponse()
                        .getContentAsString();
        String id = JsonPath.read(created, "$.id");
        String updatedAt = JsonPath.read(created, "$.updatedAt");
        mvc.perform(json(post("/api/v1/analyses"), alice, q(save)))
                .andExpect(status().isConflict());

        List<String> mine = JsonPath.read(body(as(get("/api/v1/analyses"), alice)), "$[*].id");
        assertThat(mine).contains(id);
        mvc.perform(as(get("/api/v1/analyses/" + id), bob)).andExpect(status().isNotFound());

        String shared =
                body(json(put("/api/v1/analyses/" + id + "/sharing"), alice, "{\"shared\":true}"));
        assertThat((Boolean) JsonPath.read(shared, "$.shared")).isTrue();
        List<String> sharedWithBob =
                JsonPath.read(body(as(get("/api/v1/analyses?scope=shared"), bob)), "$[*].id");
        assertThat(sharedWithBob).contains(id);
        String forBob = body(as(get("/api/v1/analyses/" + id), bob));
        assertThat((Boolean) JsonPath.read(forBob, "$.editable")).isFalse();
        String bobUpdate =
                "{'title':'x','layout':"
                        + BY_AREA
                        + ",'shared':false,'updatedAt':'"
                        + JsonPath.read(forBob, "$.updatedAt")
                        + "'}";
        mvc.perform(json(put("/api/v1/analyses/" + id), bob, q(bobUpdate)))
                .andExpect(status().isForbidden());

        String gmv = body(as(get("/api/v1/metrics/gmv"), token("sam")));
        List<String> kinds = JsonPath.read(gmv, "$.uses[*].kind");
        assertThat(kinds).contains("analysis");

        String stale =
                "{'title':'API 各大区GMV 2','layout':"
                        + BY_AREA
                        + ",'shared':true,'updatedAt':'"
                        + updatedAt
                        + "'}";
        mvc.perform(json(put("/api/v1/analyses/" + id), alice, q(stale)))
                .andExpect(status().isConflict());
        String fresh = stale.replace(updatedAt, (String) JsonPath.read(shared, "$.updatedAt"));
        String renamed = body(json(put("/api/v1/analyses/" + id), alice, q(fresh)));
        assertThat((String) JsonPath.read(renamed, "$.title")).isEqualTo("API 各大区GMV 2");

        mvc.perform(as(delete("/api/v1/analyses/" + id), bob)).andExpect(status().isForbidden());
        mvc.perform(as(delete("/api/v1/analyses/" + id), alice)).andExpect(status().isNoContent());
        mvc.perform(as(get("/api/v1/analyses/" + id), alice)).andExpect(status().isNotFound());
    }
}
