package io.staffos.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipInputStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/** 问数结果、自助分析、看板和报告四个下载入口使用同一套导出限制。 */
@TestPropertySource(
        properties =
                "spring.datasource.url=jdbc:h2:mem:exports;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH;DB_CLOSE_DELAY=-1")
class ExportAccessApiTest extends ApiTestSupport {
    private static final String EXPORT = "/api/v1/permissions/export";
    private static final String TRADE = "/api/v1/permissions/datasets/ds_trade";
    private static final String NOT_ALLOWED = "你没有导出权限，如需导出请联系平台管理员";

    @AfterEach
    void open() throws Exception {
        restrict("{'restricted':false}");
        level("null");
    }

    private void restrict(String input) throws Exception {
        String ada = token("ada");
        int version = JsonPath.read(body(as(get(EXPORT), ada)), "$.version");
        mvc.perform(json(put(EXPORT + "?version=" + version), ada, q(input)))
                .andExpect(status().isOk());
    }

    private void level(String level) throws Exception {
        String ada = token("ada");
        int version = JsonPath.read(body(as(get(TRADE), ada)), "$.version");
        mvc.perform(
                        json(
                                put(TRADE + "?version=" + version),
                                ada,
                                q(
                                        "{'rowsEnabled':false,'unmatched':'ALL','rules':[],'columns':[],'exportLevel':"
                                                + level
                                                + "}")))
                .andExpect(status().isOk());
    }

    private static String query(String metric) {
        return q(
                "{'version':'semq/v1','metrics':['"
                        + metric
                        + "'],'dimensions':['channel'],'time':{'range':{'relative':'last_week'}}}");
    }

    private MockHttpServletRequestBuilder csv(String token, String metric) throws Exception {
        String result = body(json(post("/api/v1/query"), token, query(metric)));
        return as(get("/api/v1/results/" + JsonPath.read(result, "$.resultId") + "/csv"), token);
    }

    private static MockHttpServletRequestBuilder analysis(String token, String metric) {
        return json(
                post("/api/v1/analysis/export?title=导出验收"),
                token,
                q(
                        "{'metrics':['"
                                + metric
                                + "'],'rows':['channel'],'time':{'range':{'relative':'last_week'}},"
                                + "'limit':100,'total':true,'chart':'table'}"));
    }

    private String dashboard(String token, String metric) throws Exception {
        String id =
                JsonPath.read(
                        body(
                                json(
                                        post("/api/v1/dashboards"),
                                        token,
                                        q("{'title':'导出 " + metric + "'}"))),
                        "$.id");
        mvc.perform(
                        json(
                                post("/api/v1/dashboards/" + id + "/widgets"),
                                token,
                                q("{'title':'组件','kind':'table','query':") + query(metric) + "}"))
                .andExpect(status().isOk());
        return "/api/v1/dashboards/" + id + "/export";
    }

    private String report(String token) throws Exception {
        String sid =
                JsonPath.read(
                        body(json(post("/api/v1/sessions"), token, q("{'title':'归因'}"))), "$.id");
        String base = "/api/v1/sessions/" + sid;
        mvc.perform(json(post(base + "/messages"), token, q("{'text':'为什么上周华东GMV下滑了'}")))
                .andExpect(status().isAccepted());
        long deadline = System.nanoTime() + Duration.ofSeconds(60).toNanos();
        while (true) {
            List<Map<String, Object>> log = list(body(as(get(base + "/history"), token)), "$");
            if (log.stream().anyMatch(e -> "turn_done".equals(e.get("type")))) {
                var seq =
                        log.stream()
                                .filter(e -> "report".equals(e.get("type")))
                                .findFirst()
                                .orElseThrow();
                return base + "/reports/" + seq.get("seq") + "/markdown";
            }
            assertThat(System.nanoTime()).isLessThan(deadline);
            Thread.sleep(100);
        }
    }

    /** 工作簿里所有单元格文字。 */
    private static String cells(MockHttpServletResponse file) throws Exception {
        var out = new StringBuilder();
        try (var zip = new ZipInputStream(new ByteArrayInputStream(file.getContentAsByteArray()))) {
            while (zip.getNextEntry() != null) {
                out.append(new String(zip.readAllBytes(), StandardCharsets.UTF_8));
            }
        }
        return out.toString();
    }

    private void refused(MockHttpServletRequestBuilder request, String message) throws Exception {
        mvc.perform(request)
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.message").value(message));
    }

    @Test
    void onlyChosenPeopleExportFromEveryEntry() throws Exception {
        String alice = token("alice");
        String bob = token("bob");
        mvc.perform(as(get(EXPORT), alice)).andExpect(status().isForbidden());
        mvc.perform(json(put(EXPORT + "?version=0"), alice, q("{'restricted':false}")))
                .andExpect(status().isForbidden());
        restrict("{'restricted':true,'allowed':{'everyone':false,'users':['bob'],'groups':[]}}");
        refused(csv(alice, "order_cnt"), NOT_ALLOWED);
        refused(analysis(alice, "order_cnt"), NOT_ALLOWED);
        refused(as(post(dashboard(alice, "order_cnt")), alice), NOT_ALLOWED);
        refused(as(get(report(alice)), alice), NOT_ALLOWED);
        // 只限制带走数据，不影响查看
        mvc.perform(json(post("/api/v1/query"), alice, query("gmv"))).andExpect(status().isOk());
        for (String user : List.of("bob", "ada")) {
            mvc.perform(csv(token(user), "gmv")).andExpect(status().isOk());
        }
        String can = "$.canExport";
        String capabilities = "/api/v1/permissions/capabilities";
        assertThat((Boolean) JsonPath.read(body(as(get(capabilities), alice)), can)).isFalse();
        assertThat((Boolean) JsonPath.read(body(as(get(capabilities), bob)), can)).isTrue();
        String explained =
                body(
                        as(
                                get("/api/v1/permissions/explain?user=alice&dataset=ds_trade"),
                                token("ada")));
        assertThat((String) JsonPath.read(explained, "$.export")).isEqualTo("没有导出权限");
    }

    @Test
    void aGroupGrantsExportAndCannotBeDeletedWhileItDoes() throws Exception {
        String ada = token("ada");
        String groups = "/api/v1/permissions/groups";
        String id =
                JsonPath.read(
                        body(json(post(groups), ada, q("{'name':'可导出','members':['alice']}"))),
                        "$.id");
        restrict(
                "{'restricted':true,'allowed':{'everyone':false,'users':[],'groups':['"
                        + id
                        + "']}}");
        mvc.perform(csv(token("alice"), "gmv")).andExpect(status().isOk());
        refused(csv(token("bob"), "gmv"), NOT_ALLOWED);
        mvc.perform(as(delete(groups + "/" + id), ada))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.details.uses[0]").value("导出权限"));
        restrict("{'restricted':false}");
        mvc.perform(as(delete(groups + "/" + id), ada)).andExpect(status().isOk());
    }

    @Test
    void fieldsAboveTheDatasetLevelStayInside() throws Exception {
        String alice = token("alice");
        level("0");
        String message = "「交易渠道日汇总」最高允许导出密级 0 的字段，「支付金额（元）」超出限制。去掉后可以导出";
        // 对所有人生效，包括管理员
        refused(csv(alice, "gmv"), message);
        refused(csv(token("ada"), "gmv"), message);
        refused(analysis(alice, "gmv"), message);
        refused(as(get(report(alice)), alice), message);
        mvc.perform(csv(alice, "order_cnt")).andExpect(status().isOk());
        // 看板里只有超出限制的组件不导出
        var file =
                mvc.perform(as(post(dashboard(alice, "gmv")), alice))
                        .andExpect(status().isOk())
                        .andReturn()
                        .getResponse();
        assertThat(cells(file)).contains("无法导出：" + message);

        String sam = token("sam");
        String sql =
                body(
                        json(
                                post("/api/v1/sql"),
                                sam,
                                q(
                                        "{'sql':'select channel, sum(order_cnt) n from fct_trade_di"
                                                + " group by channel','dataSource':'warehouse'}")));
        refused(
                as(get("/api/v1/results/" + JsonPath.read(sql, "$.resultId") + "/csv"), sam),
                "部分数据集限制了可以导出的字段密级，SQL 查询结果无法核对，请改用问数或自助分析导出");
        mvc.perform(
                        json(
                                put(TRADE + "?version=9"),
                                token("ada"),
                                q("{'rowsEnabled':false,'exportLevel':4}")))
                .andExpect(status().isBadRequest());
    }

    @Test
    void filesNameWhoExportedThem() throws Exception {
        String alice = token("alice");
        var xlsx =
                mvc.perform(analysis(alice, "gmv"))
                        .andExpect(status().isOk())
                        .andReturn()
                        .getResponse();
        assertThat(cells(xlsx)).contains("导出说明", "导出人", "alice", "交易渠道日汇总");
        String text =
                mvc.perform(as(get(report(alice)), alice))
                        .andExpect(status().isOk())
                        .andReturn()
                        .getResponse()
                        .getContentAsString(StandardCharsets.UTF_8);
        assertThat(text).contains("- 下载：alice，2026-12-15 ");
    }
}
