package io.staffos.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import io.staffos.app.store.MetricGovernance;
import io.staffos.common.BiException;
import io.staffos.common.Scope;
import io.staffos.common.directory.UserDirectory;
import io.staffos.common.directory.UserProfile;
import java.time.Clock;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.TestPropertySource;

@TestPropertySource(
        properties =
                "spring.datasource.url=jdbc:h2:mem:secondPhase;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH;DB_CLOSE_DELAY=-1")
class PhaseTwoApiTest extends ApiTestSupport {
    @Autowired MetricGovernance governance;
    @Autowired UserDirectory directory;
    @Autowired Clock clock;
    @Autowired JdbcClient db;

    @Test
    void calculationsAndPivotRecompileUnderTheCaller() throws Exception {
        String path = "/api/v1/analysis/run";
        String template =
                "{'metrics':['gmv'],'rows':['area','province'],'column':'channel','time':{'range':'last_week'},'limit':100,'chart':'pivot','total':true,'calculations':["
                    + "{'label':'大区总额','op':'fixed','metric':'gmv','by':['area']},"
                    + "{'label':'累计','op':'running','metric':'gmv','by':['area']},"
                    + "{'label':'排名','op':'rank','metric':'gmv','by':['area']},"
                    + "{'label':'均值','op':'moving','metric':'gmv','by':[],'window':2},{'label':'占比','op':'share','metric':'gmv','by':[]},"
                    + " {'label':'总和','op':'sum','metric':'gmv','by':[]}]}";
        String request =
                q(template.replace("'range':'last_week'", "'range':{'relative':'last_week'}"));
        String alice = token("alice");
        String response =
                mvc.perform(json(post(path), alice, request))
                        .andExpect(status().isOk())
                        .andReturn()
                        .getResponse()
                        .getContentAsString();
        List<Map<String, Object>> rows = list(response, "$.result.rows");
        assertThat(rows).hasSize(12);
        assertThat(rows).allMatch(r -> r.get("area").equals("华东"));
        double total = rows.stream().mapToDouble(r -> number(r, "gmv")).sum();
        var first = rows.getFirst();
        assertThat(number(first, "calc_4"))
                .isCloseTo(total, org.assertj.core.data.Offset.offset(0.01));
        assertThat(number(first, "calc_5")).isEqualTo(number(first, "gmv"));
        assertThat(number(first, "calc_6")).isEqualTo(1);
        assertThat(number(rows.get(1), "calc_7"))
                .isCloseTo(
                        (number(first, "gmv") + number(rows.get(1), "gmv")) / 2,
                        org.assertj.core.data.Offset.offset(0.01));
        assertThat(rows.stream().mapToDouble(r -> number(r, "calc_8")).sum())
                .isCloseTo(1.0, org.assertj.core.data.Offset.offset(0.00001));
        assertThat(number(first, "calc_9"))
                .isCloseTo(total, org.assertj.core.data.Offset.offset(0.01));
        assertThat(list(response, "$.summaries")).hasSize(5);
        assertThat(response).doesNotContain("华南");
        mvc.perform(json(post(path), alice, request.replace("fixed", "unsafe")))
                .andExpect(status().isBadRequest());
        mvc.perform(
                        json(
                                post(path),
                                alice,
                                request.replace("running", "lag")
                                        .replace("\"window\":2", "\"window\":0")))
                .andExpect(status().isBadRequest());
        String many = body(json(post(path), token("sam"), request));
        assertThat(list(many, "$.result.rows")).hasSizeGreaterThan(20);
    }

    @Test
    void analysisCalculationsOnADashboardFollowTheViewer() throws Exception {
        String sam = token("sam");
        String layout =
                q(
                        "{'metrics':['gmv'],'rows':['area','province'],'column':'channel',"
                            + "'time':{'range':{'relative':'last_week'}},'limit':500,'total':false,'chart':'table',"
                            + "'calculations':[{'label':'占比','op':'share','metric':'gmv','by':[]},"
                            + "{'label':'大区总额','op':'fixed','metric':'gmv','by':['area']}]}");
        String run = body(json(post("/api/v1/analysis/run"), sam, layout));
        var json = tools.jackson.databind.json.JsonMapper.builder().build();
        String query = json.readTree(run).get("query").toString();
        String calculations = json.readTree(layout).get("calculations").toString();
        String boards = "/api/v1/dashboards";
        String created = body(json(post(boards), sam, q("{'title':'渠道占比'}")));
        String path = boards + "/" + JsonPath.read(created, "$.id");
        String widget =
                "{\"id\":\"new\",\"kind\":\"table\",\"title\":\"占比明细\",\"query\":"
                        + query
                        + ",\"calculations\":"
                        + calculations
                        + "}";
        mvc.perform(json(post(path + "/widgets"), sam, widget.replace("\"table\"", "\"bar\"")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("柱状图中的计算字段需要包含不分组的降序排名，并且只有 1 个维度"));
        String view = body(json(post(path + "/widgets"), sam, widget));
        String id = JsonPath.read(view, "$.draft.widgets[0].id");
        assertThat((Integer) JsonPath.read(view, "$.draft.widgets[0].query.limit")).isEqualTo(500);
        body(json(put(path + "/visibility"), sam, q("{'visibility':'TENANT'}")));
        Integer version = JsonPath.read(body(as(get(path), sam)), "$.version");
        mvc.perform(as(post(path + "/publish?version=" + version), sam)).andExpect(status().isOk());

        String data = path + "/widgets/" + id + "/data";
        var all = list(body(json(post(data), sam, "{}")), "$.result.rows");
        assertThat(all).hasSizeGreaterThan(20);
        assertThat(all).isEqualTo(list(run, "$.result.rows"));
        for (var viewer : Map.of("alice", "华东", "bob", "华南").entrySet()) {
            String token = token(viewer.getKey());
            String response = body(json(post(data), token, "{}"));
            var rows = list(response, "$.result.rows");
            assertThat(rows).isNotEmpty().allMatch(r -> viewer.getValue().equals(r.get("area")));
            double total = rows.stream().mapToDouble(r -> number(r, "gmv")).sum();
            assertThat(rows.stream().mapToDouble(r -> number(r, "calc_4")).sum())
                    .isCloseTo(1.0, org.assertj.core.data.Offset.offset(0.00001));
            assertThat(number(rows.getFirst(), "calc_5"))
                    .isCloseTo(total, org.assertj.core.data.Offset.offset(0.01));
            String csv =
                    body(
                            as(
                                    get(
                                            "/api/v1/results/"
                                                    + JsonPath.read(response, "$.result.resultId")
                                                    + "/csv"),
                                    token));
            assertThat(csv).startsWith("area,province,channel,gmv,占比,大区总额\n");
        }
        String areas =
                q(
                        "{'id':'x','kind':'table','title':'大区','query':{'version':'semq/v1','metrics':['gmv'],"
                            + "'dimensions':['area'],'time':{'range':{'relative':'last_week'}}},"
                            + "'calculations':[{'label':'大区总额','op':'fixed','metric':'gmv','by':['area']}]}");
        view = body(json(post(path + "/widgets"), sam, areas));
        id = JsonPath.read(view, "$.draft.widgets[1].id");
        String drill = "{'draft':true,'drill':[{'dimension':'area','value':'华东'}]}";
        mvc.perform(json(post(path + "/widgets/" + id + "/data"), sam, q(drill)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.notices[0]").value("下钻后不再按「大区」展示，计算字段「大区总额」暂不显示，返回上一层后恢复"))
                .andExpect(jsonPath("$.result.columns[?(@.label == '大区总额')]").isEmpty());
    }

    @Test
    void crosstabsOnADashboardRecomputeTotalsAndDownloadAsShown() throws Exception {
        String sam = token("sam");
        String boards = "/api/v1/dashboards";
        String created = body(json(post(boards), sam, q("{'title':'交叉表'}")));
        String path = boards + "/" + JsonPath.read(created, "$.id");
        String widget =
                q(
                        "{'id':'new','kind':'pivot','title':'','query':{'version':'semq/v1','metrics':['gmv'],"
                            + "'dimensions':['area','channel'],'time':{'range':{'relative':'last_week'}}},"
                            + "'pivot':{'column':'channel','total':true}}");
        mvc.perform(
                        json(
                                post(path + "/widgets"),
                                sam,
                                widget.replace("\"channel\",", "\"category\",")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("交叉表的列维度必须是组件已选的维度"));
        String view = body(json(post(path + "/widgets"), sam, widget));
        String id = JsonPath.read(view, "$.draft.widgets[0].id");
        assertThat((Boolean) JsonPath.read(view, "$.draft.widgets[0].pivot.flipped")).isFalse();
        body(json(put(path + "/visibility"), sam, q("{'visibility':'TENANT'}")));
        Integer version = JsonPath.read(body(as(get(path), sam)), "$.version");
        mvc.perform(as(post(path + "/publish?version=" + version), sam)).andExpect(status().isOk());

        String alice = token("alice");
        String data = body(json(post(path + "/widgets/" + id + "/data"), alice, "{}"));
        assertThat((String) JsonPath.read(data, "$.pivot.column")).isEqualTo("channel");
        assertThat(list(data, "$.pivot.summaries")).hasSize(3);
        assertThat(data).contains("华东").doesNotContain("华南");
        String csv =
                body(
                        as(
                                get(
                                        "/api/v1/results/"
                                                + JsonPath.read(data, "$.result.resultId")
                                                + "/csv"),
                                alice));
        assertThat(csv).startsWith("大区,").contains(" · GMV", "合计 · GMV", "\n合计,");
        assertThat(csv.lines()).hasSize(3);
    }

    private static double number(Map<String, Object> row, String key) {
        return ((Number) row.get(key)).doubleValue();
    }

    @Test
    void reviewLevelsScheduleOwnershipAndOfflining() throws Exception {
        String base = "/api/v1/metrics";
        String key = "phase_two_aov";
        var sam = token("sam");
        var ada = token("ada");
        var first = record("first");
        var second = record("second");
        String metric =
                "{'metric':{'key':'phase_two_aov','name':'分级评审客单价','expression':'gmv /"
                    + " order_cnt','format':'currency','unit':'元','reason':'测试'},'policy':{'stages':[['first','second'],['ada']],'effectiveAt':'"
                        + clock.instant().plusSeconds(3600)
                        + "'}}";
        mvc.perform(json(post(base + "/composites"), sam, q(metric)))
                .andExpect(status().isCreated());
        String path = base + "/" + key + "/changes/1";
        mvc.perform(as(post(path + "/approve"), ada)).andExpect(status().isForbidden());
        governance.decide(first, key, 1, true, "第一人");
        assertThatThrownBy(() -> governance.decide(first, key, 1, true, "重复"))
                .isInstanceOf(BiException.class);
        mvc.perform(as(post(path + "/approve"), ada)).andExpect(status().isForbidden());
        governance.decide(second, key, 1, true, "第二人");
        mvc.perform(as(post(path + "/approve"), ada))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("REVIEW"));
        mvc.perform(as(get(path + "/progress"), sam))
                .andExpect(jsonPath("$.ready").value(true))
                .andExpect(jsonPath("$.votes.length()").value(3));
        String id = key + "@v1";
        governance.activate(id);
        assertThat(governance.due()).doesNotContain(id);
        db.sql("UPDATE metric_approval SET due_at=? WHERE caliber_id=?")
                .params(java.sql.Timestamp.from(clock.instant().minusSeconds(1)), id)
                .update();
        governance.activate(id);
        governance.activate(id);
        String detail = body(as(get(base + "/" + key), sam));
        assertThat((String) JsonPath.read(detail, "$.current.caliberId")).isEqualTo(id);
        String owner = JsonPath.read(detail, "$.owner");
        String off =
                q(
                        "{'owner':'ada','expectedOwner':'"
                                + owner
                                + "','offline':true,'expectedOffline':false,'reason':'更换负责人并停用'}");
        mvc.perform(json(post(base + "/" + key + "/manage"), token("alice"), off))
                .andExpect(status().isForbidden());
        mvc.perform(json(post(base + "/" + key + "/manage"), sam, off))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.offline").value(true))
                .andExpect(jsonPath("$.owner").value("ada"));
        mvc.perform(as(get(base + "/" + key), token("alice"))).andExpect(status().isNotFound());
        String query = q("{'version':'semq/v1','metrics':['phase_two_aov']}");
        mvc.perform(json(post("/api/v1/query"), ada, query)).andExpect(status().is4xxClientError());
        mvc.perform(
                        json(
                                post(base + "/" + key + "/manage"),
                                sam,
                                q(
                                        "{'owner':'ada','expectedOwner':'ada','offline':false,'expectedOffline':true,'reason':'恢复'}")))
                .andExpect(status().isOk());
        mvc.perform(json(post("/api/v1/query"), ada, query)).andExpect(status().isOk());
    }

    private Scope record(String name) {
        Scope scope = new Scope("t1", "default", name, Set.of("admin"), Map.of(), 3);
        directory.record(new UserProfile(scope, name, null, clock.instant()));
        return scope;
    }

    @Test
    void retiredVersionComparisonIsReadOnly() throws Exception {
        String url = "/api/v1/metrics/gmv/compare?left=1&right=2";
        mvc.perform(as(get(url), token("sam")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.weeks.length()").value(8));
        mvc.perform(as(get(url), token("alice"))).andExpect(status().isForbidden());
        mvc.perform(as(get("/api/v1/metrics/gmv"), token("sam")))
                .andExpect(jsonPath("$.current.version").value(2))
                .andExpect(jsonPath("$.versions[0].status").value("retired"));
    }
}
