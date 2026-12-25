package io.staffos.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import io.staffos.semantic.model.Metric;
import io.staffos.semantic.service.SemanticRepository;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;

/** 看板版本历史接口：列表、按查看人权限预览、写回草稿、冲突、失效引用和清理。 */
class DashboardVersionApiTest extends ApiTestSupport {
    private static final String BASE = "/api/v1/dashboards/";
    private static final String BY_AREA =
            "{'id':'w1','kind':'table','title':'大区占比','query':{'version':'semq/v1','metrics':['gmv'],"
                + "'dimensions':['area'],'time':{'range':{'relative':'last_week'}},"
                + "'order_by':[{'field':'gmv','desc':true}],'limit':50},"
                + "'calculations':[{'label':'占比','metric':'gmv','op':'share','by':[]}]}";
    private static final String ORDERS =
            "{'id':'w2','kind':'kpi','title':'订单','query':{'version':'semq/v1','metrics':['order_cnt'],"
                + "'time':{'range':{'relative':'last_week'}}}}";

    @Autowired JdbcClient jdbc;
    @Autowired SemanticRepository semantics;

    private static int version(String view) {
        return JsonPath.read(view, "$.version");
    }

    private String publish(String token, String id, String title, String widget) throws Exception {
        String draft = q("{'title':'" + title + "','widgets':[" + widget + "]}");
        int at = version(body(as(get(BASE + id), token)));
        String saved = body(json(put(BASE + id + "?version=" + at), token, draft));
        String view = body(as(post(BASE + id + "/publish?version=" + version(saved)), token));
        assertThat((String) JsonPath.read(view, "$.status")).isEqualTo("PUBLISHED");
        return view;
    }

    /** alice 的共享看板：第 1 版是带占比的大区表格，第 2 版只有订单数。 */
    private String twoVersions(String alice) throws Exception {
        String id =
                JsonPath.read(
                        body(json(post("/api/v1/dashboards"), alice, q("{'title':'版本历史'}"))),
                        "$.id");
        body(json(put(BASE + id + "/visibility"), alice, q("{'visibility':'TENANT'}")));
        publish(alice, id, "第一版", BY_AREA);
        publish(alice, id, "第二版", ORDERS);
        return id;
    }

    @Test
    void restoreGoesThroughTheDraftAndANewPublish() throws Exception {
        String alice = token("alice");
        String guest = token("guest");
        String id = twoVersions(alice);

        String list = body(as(get(BASE + id + "/versions"), alice));
        assertThat((List<Integer>) JsonPath.read(list, "$[*].number")).containsExactly(2, 1);
        assertThat((List<String>) JsonPath.read(list, "$[*].title")).containsExactly("第二版", "第一版");
        assertThat((List<Boolean>) JsonPath.read(list, "$[*].current"))
                .containsExactly(true, false);
        assertThat((List<String>) JsonPath.read(list, "$[*].publishedBy")).containsOnly("alice");

        mvc.perform(as(get(BASE + id + "/versions/1"), alice))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content.title").value("第一版"))
                .andExpect(jsonPath("$.content.widgets[0].calculations[0].label").value("占比"))
                .andExpect(jsonPath("$.problems.length()").value(0));

        int at = version(body(as(get(BASE + id), alice)));
        mvc.perform(as(post(BASE + id + "/versions/1/restore?version=" + at), alice))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CHANGED"))
                .andExpect(jsonPath("$.draft.title").value("第一版"))
                .andExpect(jsonPath("$.draft.widgets[0].calculations[0].op").value("share"))
                .andExpect(jsonPath("$.published.title").value("第二版"));
        mvc.perform(as(get(BASE + id), guest))
                .andExpect(jsonPath("$.published.title").value("第二版"));

        mvc.perform(as(post(BASE + id + "/publish?version=" + (at + 1)), alice))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.publishedVersion").value(3));
        mvc.perform(as(get(BASE + id), guest))
                .andExpect(jsonPath("$.published.title").value("第一版"));

        List<String> actions =
                JsonPath.read(
                        body(as(get("/api/v1/audit"), token("sam"))),
                        "$[?(@.target == '" + id + "')].action");
        assertThat(actions).contains("dashboard.restore", "dashboard.view-version");
    }

    @Test
    void previewFollowsTheCallersPermissionsAndOnlyEditorsHaveIt() throws Exception {
        String alice = token("alice");
        String id = twoVersions(alice);
        String data = BASE + id + "/versions/1/widgets/w1/data";

        String mine = body(json(post(data), alice, "{}"));
        assertThat((List<String>) JsonPath.read(mine, "$.result.rows[*].area"))
                .containsExactly("华东");
        assertThat((String) JsonPath.read(mine, "$.result.sql")).isEmpty();
        String all = body(json(post(data), token("ada"), "{}"));
        assertThat((List<String>) JsonPath.read(all, "$.result.rows[*].area"))
                .containsExactlyInAnyOrder("华东", "华南", "华北");

        for (String user : List.of("bob", "guest")) {
            String token = token(user);
            mvc.perform(as(get(BASE + id), token)).andExpect(status().isOk());
            mvc.perform(as(get(BASE + id + "/versions"), token))
                    .andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.message").value("只有看板的创建人和平台管理员可以查看和恢复历史版本"));
            mvc.perform(as(get(BASE + id + "/versions/1"), token))
                    .andExpect(status().isForbidden());
            mvc.perform(json(post(data), token, "{}")).andExpect(status().isForbidden());
            mvc.perform(as(post(BASE + id + "/versions/1/restore?version=9"), token))
                    .andExpect(status().isForbidden());
        }
        mvc.perform(as(get(BASE + id + "/versions/9"), alice))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.message").value("第 9 版不存在或已清理，每个看板只保留最近 30 版"));
    }

    @Test
    void aStaleRestoreConflictsAndKeepsTheOtherEdit() throws Exception {
        String alice = token("alice");
        String id = twoVersions(alice);
        int stale = version(body(as(get(BASE + id), alice)));
        String edit = q("{'title':'管理员改过','widgets':[" + ORDERS + "]}");
        mvc.perform(json(put(BASE + id + "?version=" + stale), token("ada"), edit))
                .andExpect(status().isOk());

        mvc.perform(as(post(BASE + id + "/versions/1/restore?version=" + stale), alice))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("CONFLICT"))
                .andExpect(jsonPath("$.message").value("看板已被修改，请刷新后再编辑"));
        mvc.perform(as(get(BASE + id), alice)).andExpect(jsonPath("$.draft.title").value("管理员改过"));
    }

    @Test
    void aVersionUsingARetiredMetricSaysSoInChinese() throws Exception {
        String alice = token("alice");
        String id = twoVersions(alice);
        publish(alice, id, "第三版", BY_AREA);
        Metric orders = semantics.current().metric("order_cnt").orElseThrow();
        semantics.update(b -> b.putMetric(orders.governed(orders.owner(), true)));
        try {
            String reason = "指标「" + orders.name() + "」已下线";
            mvc.perform(as(get(BASE + id + "/versions/2"), alice))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.problems[0]").value("组件「订单」：" + reason));
            mvc.perform(json(post(BASE + id + "/versions/2/widgets/w2/data"), alice, "{}"))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.message").value(reason));

            int at = version(body(as(get(BASE + id), alice)));
            mvc.perform(as(post(BASE + id + "/versions/2/restore?version=" + at), alice))
                    .andExpect(status().isOk());
            mvc.perform(as(post(BASE + id + "/publish?version=" + (at + 1)), alice))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.message").value("组件「订单」：" + reason));
            mvc.perform(as(get(BASE + id), alice))
                    .andExpect(jsonPath("$.published.title").value("第三版"));
        } finally {
            semantics.update(b -> b.putMetric(orders));
        }
    }

    @Test
    void oldVersionsArePrunedAndDeletedWithTheDashboard() throws Exception {
        String alice = token("alice");
        String id = twoVersions(alice);
        jdbc.sql("UPDATE dashboard SET published_version = 30 WHERE id = ?").param(id).update();
        publish(alice, id, "第三十一版", ORDERS);
        assertThat(versions(id)).containsExactly(2, 31);

        mvc.perform(as(delete(BASE + id), alice)).andExpect(status().isNoContent());
        assertThat(versions(id)).isEmpty();
    }

    /** 协议改名前保存的看板：草稿、已发布内容和历史都能打开、取数、恢复，历史原文不被改写。 */
    @Test
    void dashboardsSavedUnderTheFormerProtocolNameStillWork() throws Exception {
        String alice = token("alice");
        String id = twoVersions(alice);
        for (String column : List.of("draft", "published")) {
            jdbc.sql(
                            "UPDATE dashboard SET "
                                    + column
                                    + " = REPLACE("
                                    + column
                                    + ", 'semq/v1', 'sq/1') WHERE id = ?")
                    .param(id)
                    .update();
        }
        jdbc.sql(
                        "UPDATE dashboard_version SET content = REPLACE(content, 'semq/v1', 'sq/1')"
                                + " WHERE dashboard_id = ?")
                .param(id)
                .update();
        assertThat(contents(id)).hasSize(2).allMatch(c -> c.contains("\"sq/1\""));

        mvc.perform(as(get("/api/v1/dashboards"), alice)).andExpect(status().isOk());
        String view = body(as(get(BASE + id), alice));
        assertThat((String) JsonPath.read(view, "$.status")).isEqualTo("PUBLISHED");
        assertThat((String) JsonPath.read(view, "$.published.widgets[0].query.version"))
                .isEqualTo("semq/v1");
        String rows = body(json(post(BASE + id + "/versions/1/widgets/w1/data"), alice, "{}"));
        assertThat((List<String>) JsonPath.read(rows, "$.result.rows[*].area"))
                .containsExactly("华东");

        mvc.perform(as(post(BASE + id + "/versions/1/restore?version=" + version(view)), alice))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.draft.title").value("第一版"));
        mvc.perform(as(post(BASE + id + "/publish?version=" + (version(view) + 1)), alice))
                .andExpect(status().isOk());
        assertThat(contents(id).subList(0, 2)).allMatch(c -> c.contains("\"sq/1\""));
        assertThat(contents(id).get(2)).contains("semq/v1").doesNotContain("\"sq/1\"");
    }

    private List<String> contents(String id) {
        return jdbc.sql(
                        "SELECT content FROM dashboard_version WHERE dashboard_id = ? ORDER BY"
                                + " version_no")
                .param(id)
                .query(String.class)
                .list();
    }

    private List<Integer> versions(String id) {
        return jdbc.sql(
                        "SELECT version_no FROM dashboard_version WHERE dashboard_id = ? ORDER BY"
                                + " version_no")
                .param(id)
                .query(Integer.class)
                .list();
    }
}
