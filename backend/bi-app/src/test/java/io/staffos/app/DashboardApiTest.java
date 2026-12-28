package io.staffos.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import tools.jackson.databind.json.JsonMapper;

class DashboardApiTest extends ApiTestSupport {
    @Autowired JsonMapper mapper;

    /** alice builds a shared dashboard from a question and publishes it; returns its id. */
    private String published(String alice, String title) throws Exception {
        String created =
                body(json(post("/api/v1/dashboards"), alice, q("{'title':'" + title + "'}")));
        String id = JsonPath.read(created, "$.id");

        // The widget comes back from the question parser and goes straight back in: queries
        // serialized by the API must parse again.
        String made =
                body(
                        json(
                                post("/api/v1/dashboards/widgets/from-question"),
                                alice,
                                q("{'question':'上周各大区的GMV'}")));
        Map<String, Object> widget = JsonPath.read(made, "$.widget");
        assertThat(widget).containsEntry("kind", "bar");
        String view =
                body(
                        json(
                                post("/api/v1/dashboards/" + id + "/widgets"),
                                alice,
                                mapper.writeValueAsString(widget)));
        int version = JsonPath.read(view, "$.version");
        String draft = mapper.writeValueAsString(JsonPath.read(view, "$.draft"));
        // Add dashboard filters to the draft the API returned.
        Map<String, Object> d = mapper.readValue(draft, Map.class);
        d.put(
                "filters",
                Map.of(
                        "time", Map.of("default", Map.of("relative", "last_week")),
                        "dimensions", List.of(Map.of("dimension", "area", "default", List.of()))));
        view =
                body(
                        json(
                                put("/api/v1/dashboards/" + id + "?version=" + version),
                                alice,
                                mapper.writeValueAsString(d)));
        version = JsonPath.read(view, "$.version");
        body(
                json(
                        put("/api/v1/dashboards/" + id + "/visibility"),
                        alice,
                        q("{'visibility':'TENANT'}")));
        mvc.perform(
                        as(
                                post(
                                        "/api/v1/dashboards/"
                                                + id
                                                + "/publish?version="
                                                + (version + 1)),
                                alice))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("PUBLISHED"));
        return id;
    }

    private String firstWidget(String token, String id) throws Exception {
        return JsonPath.read(
                body(as(get("/api/v1/dashboards/" + id), token)), "$.published.widgets[0].id");
    }

    @Test
    void sharedDashboardShowsEachViewerTheirOwnRows() throws Exception {
        String alice = token("alice");
        String bob = token("bob");
        String id = published(alice, "大区周报");
        String w = firstWidget(bob, id);

        String aliceData =
                body(
                        json(
                                post("/api/v1/dashboards/" + id + "/widgets/" + w + "/data"),
                                alice,
                                "{}"));
        String bobData =
                body(json(post("/api/v1/dashboards/" + id + "/widgets/" + w + "/data"), bob, "{}"));
        List<String> aliceAreas = JsonPath.read(aliceData, "$.result.rows[*].area");
        List<String> bobAreas = JsonPath.read(bobData, "$.result.rows[*].area");
        assertThat(aliceAreas).containsOnly("华东");
        assertThat(bobAreas).containsOnly("华南");
        assertThat((String) JsonPath.read(bobData, "$.result.sql")).isEmpty();
        assertThat((Boolean) JsonPath.read(bobData, "$.timeFollowed")).isTrue();

        // Filter values follow the row policy.
        mvc.perform(as(get("/api/v1/dashboards/" + id + "/filters/area/values"), bob))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0]").value("华南"))
                .andExpect(jsonPath("$.length()").value(1));

        // A filter the dashboard does not offer is refused.
        mvc.perform(
                        json(
                                post("/api/v1/dashboards/" + id + "/widgets/" + w + "/data"),
                                bob,
                                q("{'dimensions':{'province':['广东']}}")))
                .andExpect(status().isBadRequest());

        // Only the owner edits; the viewer reads.
        String guest = token("guest");
        mvc.perform(as(get("/api/v1/dashboards/" + id), guest))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.canEdit").value(false))
                .andExpect(jsonPath("$.draft").doesNotExist());
        mvc.perform(json(put("/api/v1/dashboards/" + id + "?version=0"), guest, q("{'title':'x'}")))
                .andExpect(status().isForbidden());
        mvc.perform(json(post("/api/v1/dashboards"), guest, q("{'title':'x'}")))
                .andExpect(status().isForbidden());
        mvc.perform(as(get("/api/v1/dashboards/capabilities"), guest))
                .andExpect(jsonPath("$.canCreate").value(false));
        mvc.perform(as(get("/api/v1/dashboards/capabilities"), bob))
                .andExpect(jsonPath("$.canCreate").value(true));
    }

    @Test
    void impactListsTheDashboardAndPrivateOnesStayHidden() throws Exception {
        String alice = token("alice");
        String id = published(alice, "GMV 影响面");
        String sam = token("sam");
        String impact = body(as(get("/api/v1/semantic/metrics/gmv/impact"), sam));
        List<String> assets = JsonPath.read(impact, "$.assets");
        assertThat(assets).anyMatch(a -> a.contains("GMV 影响面") && a.contains(id));

        String priv =
                JsonPath.read(
                        body(json(post("/api/v1/dashboards"), alice, q("{'title':'私有'}"))), "$.id");
        mvc.perform(as(get("/api/v1/dashboards/" + priv), token("bob")))
                .andExpect(status().isNotFound());
        List<String> bobList =
                JsonPath.read(body(as(get("/api/v1/dashboards"), token("bob"))), "$[*].id");
        assertThat(bobList).contains(id).doesNotContain(priv);

        mvc.perform(as(delete("/api/v1/dashboards/" + priv), alice))
                .andExpect(status().isNoContent());
    }

    @Test
    void badWidgetsAreRejectedWithAReason() throws Exception {
        String alice = token("alice");
        String id =
                JsonPath.read(
                        body(json(post("/api/v1/dashboards"), alice, q("{'title':'坏组件'}"))),
                        "$.id");
        mvc.perform(
                        json(
                                post("/api/v1/dashboards/" + id + "/widgets"),
                                alice,
                                q(
                                        "{'kind':'kpi','query':{'version':'semq/v1','metrics':['stock_qty'],'time':{'range':{'relative':'last_week'}}}}")))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("组件")));
        mvc.perform(
                        json(
                                post("/api/v1/dashboards/widgets/preview"),
                                alice,
                                q(
                                        "{'kind':'kpi','query':{'version':'semq/v1','metrics':['gmv'],'time':{'range':{'relative':'last_week'}}}}")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.result.rows.length()").value(1));
        String clarify =
                body(
                        json(
                                post("/api/v1/dashboards/widgets/from-question"),
                                alice,
                                q("{'question':'随便看看'}")));
        assertThat((Object) JsonPath.read(clarify, "$.widget")).isNull();
    }

    @Test
    void measureAndTimeButtonsCanMakeWidgetsWithoutAnotherQuestion() throws Exception {
        String sam = token("sam");
        String path = "/api/v1/dashboards/widgets/from-question";
        for (String text : List.of("上周各品类验收压仓量", "上周各品类验收压仓量是多少", "本季度GMV增速", "上周各渠道期末库存前3名")) {
            var first =
                    mapper.readTree(
                            body(
                                    json(
                                            post(path),
                                            sam,
                                            mapper.writeValueAsString(Map.of("question", text)))));
            assertThat(first.path("options").size()).as(text).isPositive();
            for (var item : first.path("options")) {
                String alternative = item.asString();
                assertThat(alternative).isNotEqualTo(text).doesNotContain("验收压仓量");
                if (text.contains("前3名")) {
                    assertThat(alternative).contains("前3名");
                }
                if (text.contains("季度")) {
                    assertThat(alternative).contains("同比");
                }
                var second =
                        mapper.readTree(
                                body(
                                        json(
                                                post(path),
                                                sam,
                                                mapper.writeValueAsString(
                                                        Map.of("question", alternative)))));
                assertThat(second.path("widget").isObject()).as(alternative).isTrue();
                if (text.contains("验收压仓量")) {
                    var query = second.path("widget").path("query");
                    assertThat(query.path("dimensions").path(0).path("dimension").asString())
                            .isEqualTo("category");
                    assertThat(query.path("metrics").path(0).path("metric").asString())
                            .isEqualTo("stock_qty");
                }
            }
        }
    }

    @Test
    void incompatibleQuestionsOfferOnesThatMakeAWidget() throws Exception {
        String sam = token("sam");
        String path = "/api/v1/dashboards/widgets/from-question";
        String clarify = body(json(post(path), sam, q("{'question':'上周各渠道期末库存'}")));
        assertThat((Object) JsonPath.read(clarify, "$.widget")).isNull();
        assertThat(JsonPath.<String>read(clarify, "$.clarify")).isEqualTo("「期末库存」没有「渠道」维度，可以改为：");
        List<String> options = JsonPath.read(clarify, "$.options");
        assertThat(options).containsExactly("上周按大区的期末库存", "上周按品类的期末库存", "上周的期末库存");
        for (String option : options) {
            String made =
                    body(
                            json(
                                    post(path),
                                    sam,
                                    mapper.writeValueAsString(Map.of("question", option))));
            Map<String, Object> widget = JsonPath.read(made, "$.widget");
            mvc.perform(
                            json(
                                    post("/api/v1/dashboards/widgets/preview"),
                                    sam,
                                    mapper.writeValueAsString(widget)))
                    .andExpect(status().isOk());
        }
    }

    @Test
    void longTablesComeWholeOnThePageAndInTheDownload() throws Exception {
        String alice = token("alice");
        String id =
                JsonPath.read(
                        body(json(post("/api/v1/dashboards"), alice, q("{'title':'每日明细'}"))),
                        "$.id");
        String table =
                "{'id':'new','kind':'table','title':'%s','query':{'version':'semq/v1',"
                        + "'metrics':[{'metric':'gmv'}],"
                        + "'dimensions':[{'dimension':'province'},{'dimension':'channel'}],"
                        + "'time':{'grain':'day','range':{'relative':'last_n_days','n':%d}}}}";
        for (int days : List.of(7, 60)) {
            body(
                    json(
                            post("/api/v1/dashboards/" + id + "/widgets"),
                            alice,
                            q(table.formatted(days + " 天", days))));
        }
        List<String> widgets =
                JsonPath.read(
                        body(as(get("/api/v1/dashboards/" + id), alice)), "$.draft.widgets[*].id");
        String week = widgetData(alice, id, widgets.get(0));
        String long60 = widgetData(alice, id, widgets.get(1));

        int rows = JsonPath.read(week, "$.result.rows.length()");
        assertThat(rows).isGreaterThan(20).isLessThan(200);
        assertThat((Boolean) JsonPath.read(week, "$.result.truncated")).isFalse();
        assertThat((Integer) JsonPath.read(long60, "$.result.rows.length()")).isEqualTo(200);
        assertThat((Boolean) JsonPath.read(long60, "$.result.truncated")).isTrue();

        // CSV 与页面行数一致，另有一行表头。
        for (String d : List.of(week, long60)) {
            String csv =
                    body(
                            as(
                                    get(
                                            "/api/v1/results/"
                                                    + JsonPath.read(d, "$.result.resultId")
                                                    + "/csv"),
                                    alice));
            assertThat(csv.lines())
                    .hasSize((Integer) JsonPath.read(d, "$.result.rows.length()") + 1);
        }
    }

    private String widgetData(String token, String id, String widget) throws Exception {
        return body(
                json(
                        post("/api/v1/dashboards/" + id + "/widgets/" + widget + "/data"),
                        token,
                        q("{'draft':true}")));
    }

    @Test
    void drillDownAndExport() throws Exception {
        String alice = token("alice");
        String id = published(alice, "大区下钻");
        String w = firstWidget(alice, id);

        String drilled =
                body(
                        json(
                                post("/api/v1/dashboards/" + id + "/widgets/" + w + "/data"),
                                alice,
                                q("{'drill':[{'dimension':'area','value':'华东'}]}")));
        assertThat((String) JsonPath.read(drilled, "$.drill.at")).isEqualTo("province");
        assertThat((List<String>) JsonPath.read(drilled, "$.result.rows[*].province"))
                .isNotEmpty()
                .allMatch(p -> List.of("上海", "浙江", "江苏").contains(p));

        String catalog = body(as(get("/api/v1/semantic/catalog"), alice));
        assertThat(
                        (List<String>)
                                JsonPath.read(
                                        catalog, "$.dimensions[?(@.key == 'province')].parent"))
                .containsExactly("area");

        var result =
                mvc.perform(
                                json(
                                        post("/api/v1/dashboards/" + id + "/export"),
                                        alice,
                                        q(
                                                "{'dimensions':{'area':['华东']},'drill':{'"
                                                        + w
                                                        + "':[{'dimension':'area','value':'华东'}]}}")))
                        .andExpect(status().isOk())
                        .andReturn()
                        .getResponse();
        assertThat(result.getContentType())
                .isEqualTo("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet");
        assertThat(result.getHeader("Content-Disposition"))
                .startsWith("attachment;")
                .contains(".xlsx");
        byte[] xlsx = result.getContentAsByteArray();
        assertThat(xlsx[0]).isEqualTo((byte) 'P');
        assertThat(xlsx[1]).isEqualTo((byte) 'K');

        // An empty body exports with the dashboard's defaults.
        mvc.perform(as(post("/api/v1/dashboards/" + id + "/export"), alice))
                .andExpect(status().isOk());
        mvc.perform(
                        json(
                                post("/api/v1/dashboards/" + id + "/export"),
                                alice,
                                q("{'drill':{'nope':[]}}")))
                .andExpect(status().isBadRequest());
        mvc.perform(
                        json(
                                post("/api/v1/dashboards/" + id + "/export"),
                                alice,
                                q("{'refresh':true}")))
                .andExpect(status().isBadRequest());

        List<String> actions =
                JsonPath.read(
                        body(as(get("/api/v1/audit"), token("sam"))),
                        "$[?(@.user == 'alice')].action");
        assertThat(actions).contains("dashboard.export");
    }
}
