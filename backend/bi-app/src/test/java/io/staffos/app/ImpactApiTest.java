package io.staffos.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import io.staffos.app.intelligence.GraphFaults;
import io.staffos.app.intelligence.GraphIndex;
import io.staffos.app.intelligence.GraphProjector;
import io.staffos.app.intelligence.GraphSyncJob;
import io.staffos.app.intelligence.ImpactService;
import io.staffos.app.store.SharedSemantics;
import io.staffos.metrics.MetricService;
import io.staffos.modeling.ModelingService;
import io.staffos.query.QueryService;
import io.staffos.query.acl.PermissionEngine;
import io.staffos.query.demo.DemoModel;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import tools.jackson.databind.json.JsonMapper;

class ImpactApiTest extends ApiTestSupport {
    private static final String PREVIEW = "/api/v1/semantic/impact/preview";
    private static final String CHECK = "/api/v1/semantic/impact/validate";
    private static final String STATUS = "/api/v1/admin/graph/status";
    private static final String FIELD =
            q("{'type':'field','key':'ds_trade.is_test_account','version':0}");
    @Autowired JsonMapper mapper;
    @Autowired SharedSemantics semantics;
    @Autowired GraphProjector projector;
    @Autowired JdbcClient db;
    @Autowired QueryService queries;
    @Autowired ModelingService modeling;
    @Autowired MetricService metrics;
    @Autowired PermissionEngine permissions;

    @Test
    void scopedCatalogAndColumnRoutes() throws Exception {
        String sam = token("sam");
        String path = "/api/v1/semantic/lineage";
        var input =
                q(
                        "{'kind':'source','key':'warehouse','table':'fct_trade_di','column':'pay_amount'}");
        var result = body(json(post(path), sam, input));
        assertThat(result)
                .contains("fct_trade_di", "pay_amount", "GMV", "交易渠道日汇总")
                .doesNotContain("is_test_account", "top_buyer_phone", "stock_qty");
        assertThat(body(as(get(path + "/catalog"), sam)))
                .contains("交易渠道日汇总")
                .doesNotContain("top_buyer_phone");
        mvc.perform(json(post(path), token("alice"), input)).andExpect(status().isForbidden());
        mvc.perform(as(get(path + "/catalog"), token("alice"))).andExpect(status().isForbidden());
    }

    @Test
    void filterImpactsOnlyItsConsumersAndValidatesWithoutPublishing() throws Exception {
        String sam = token("sam");
        long version = semantics.current().version();
        var preview = body(json(post(PREVIEW), sam, FIELD));
        List<String> items = JsonPath.read(preview, "$.items[?(@.kind == 'metric')].key");
        assertThat(items).containsExactlyInAnyOrder("gmv", "refund_amount", "pay_cvr", "order_cnt");
        assertThat(preview)
                .contains("vq_channel_gmv_last_week", "过滤条件", "pay_cvr@v2")
                .doesNotContain("pay_cvr@v1", "stock_qty");
        var check =
                mapper.writeValueAsString(
                        Map.of(
                                "target",
                                mapper.readTree(FIELD),
                                "previewId",
                                JsonPath.<String>read(preview, "$.previewId"),
                                "ids",
                                JsonPath.<List<String>>read(
                                        preview, "$.items[?(@.kind == 'verified')].id")));
        assertThat(body(json(post(CHECK), sam, check))).contains("试编译通过");
        mvc.perform(json(post(CHECK), token("ada"), check)).andExpect(status().isConflict());
        mvc.perform(json(post(PREVIEW), token("guest"), FIELD)).andExpect(status().isForbidden());
        mvc.perform(json(post(PREVIEW), sam, FIELD.replace("is_test_account", "top_buyer_phone")))
                .andExpect(status().isNotFound());
        mvc.perform(as(get(STATUS), sam)).andExpect(status().isForbidden());
        mvc.perform(as(get(STATUS), token("ada"))).andExpect(status().isOk());
        assertThat(semantics.current().version()).isEqualTo(version);
    }

    @Test
    void assetDeletionInvalidatesPreviewAndPrivateDraftStaysPrivate() throws Exception {
        String sam = token("sam");
        String alice = token("alice");
        String ada = token("ada");
        String id =
                JsonPath.read(
                        body(json(post("/api/v1/dashboards"), alice, q("{'title':'私有影响分析'}"))),
                        "$.id");
        String url = "/api/v1/dashboards/" + id;
        String check;
        try {
            mvc.perform(
                            json(
                                    post(url + "/widgets"),
                                    alice,
                                    q(
                                            "{'kind':'kpi','query':{'version':'semq/v1','metrics':['gmv'],'time':{'range':{'relative':'last_week'}}}}")))
                    .andExpect(status().is2xxSuccessful());
            assertThat(body(json(post(PREVIEW), sam, FIELD))).doesNotContain("私有影响分析", id);
            var otherTenant =
                    new io.staffos.common.Scope(
                            "t2", "w1", "ada", java.util.Set.of("admin"), Map.of(), 3);
            var isolated =
                    service(new GraphIndex("", "", ""))
                            .preview(
                                    otherTenant,
                                    new ImpactService.ImpactTarget(
                                            "field", "ds_trade.is_test_account", 0));
            assertThat(isolated.items())
                    .extracting(ImpactService.ImpactItem::key)
                    .doesNotContain(id);
            String trace = "/api/v1/semantic/lineage";
            String target = q("{'kind':'draft','key':'" + id + "'}");
            mvc.perform(json(post(trace), sam, target)).andExpect(status().isNotFound());
            assertThat(body(json(post(trace), ada, target)))
                    .contains("私有影响分析", "pay_amount", "GMV");
            String preview = body(json(post(PREVIEW), ada, FIELD));
            assertThat(preview).contains("私有影响分析", id);
            check =
                    mapper.writeValueAsString(
                            Map.of(
                                    "target",
                                    mapper.readTree(FIELD),
                                    "previewId",
                                    JsonPath.<String>read(preview, "$.previewId"),
                                    "ids",
                                    JsonPath.<List<String>>read(
                                            preview, "$.items[?(@.kind == 'draft')].id")));
            assertThat(body(json(post(CHECK), ada, check))).contains("试编译通过");
        } finally {
            mvc.perform(as(delete(url), alice)).andExpect(status().isNoContent());
        }
        mvc.perform(json(post(CHECK), ada, check)).andExpect(status().isConflict());
    }

    @Test
    void overlayUsesSavedDraftAndRejectsStaleVersion() throws Exception {
        String sam = token("sam");
        String path = "/api/v1/datasets";
        String key = "impact_test_ds";
        try {
            mvc.perform(
                            json(
                                    post(path),
                                    sam,
                                    q(
                                            "{'key':'impact_test_ds','name':'发布前核验','domain':'trade','dataSource':'warehouse','table':'fct_traffic_di'}")))
                    .andExpect(status().is2xxSuccessful());
            String request = q("{'type':'dataset','key':'impact_test_ds','version':0}");
            mvc.perform(json(post(PREVIEW), sam, request)).andExpect(status().isOk());
            mvc.perform(json(post(PREVIEW), sam, request.replace("0", "1")))
                    .andExpect(status().isConflict());
            assertThat(semantics.current().dataset(key)).isEmpty();
        } finally {
            body(as(delete(path + "/" + key), sam));
        }
    }

    @Test
    void unconfiguredServiceStillShowsLocalEvidence() {
        var service = service(new GraphIndex("", "", ""));
        var preview =
                service.preview(
                        DemoModel.admin("ada"),
                        new ImpactService.ImpactTarget("field", "ds_trade.pay_amount", 0));
        assertThat(preview.engine()).isEqualTo("local");
        assertThat(preview.complete()).isFalse();
        assertThat(preview.items()).extracting(ImpactService.ImpactItem::key).contains("gmv");
    }

    private ImpactService service(GraphIndex index) {
        var job = new GraphSyncJob(index, projector, semantics, db, "impact", "t1");
        return new ImpactService(
                semantics, projector, job, permissions, modeling, metrics, queries);
    }

    @Test
    @EnabledIfEnvironmentVariable(
            named = "BI_TEST_GRAPH_URL",
            matches = "http://127[.]0[.]0[.]1:[0-9]+/db/neo4j/query/v2")
    void realNeo4jBuildReadAndCorruptionRecovery() throws Exception {
        String url = System.getenv("BI_TEST_GRAPH_URL");
        String pass = System.getenv("BI_TEST_GRAPH_PASSWORD");
        GraphIndex index = new GraphIndex(url, "neo4j", pass);
        GraphSyncJob job = new GraphSyncJob(index, projector, semantics, db, "impact", "t1");
        var service = service(index);
        var scope = DemoModel.admin("ada");
        var target = new ImpactService.ImpactTarget("field", "ds_trade.is_test_account", 0);
        GraphFaults.sync(job, "t1");
        var first = service.preview(scope, target);
        assertThat(first.engine()).isEqualTo("neo4j");
        assertThat(first.items())
                .extracting(ImpactService.ImpactItem::key)
                .contains("gmv", "pay_cvr", "vq_channel_gmv_last_week");
        String ns =
                db.sql("SELECT active_ns FROM bi_graph_build WHERE tenant='t1'")
                        .query(String.class)
                        .single();
        GraphFaults.removeFilters(index, ns);
        var fallback = service.preview(scope, target);
        assertThat(fallback.engine()).isEqualTo("local");
        assertThat(fallback.items()).isEqualTo(first.items());
        assertThat(fallback.complete()).isFalse();
        GraphFaults.sync(job, "t1");
        assertThat(service.preview(scope, target).engine()).isEqualTo("neo4j");
        assertThat(job.status("t1").failures()).isPositive();
        var shadow = new GraphSyncJob(index, projector, semantics, db, "shadow", "t1");
        var local =
                new ImpactService(
                        semantics, projector, shadow, permissions, modeling, metrics, queries);
        assertThat(local.preview(scope, target).engine()).isEqualTo("local");
        db.sql(
                        "UPDATE bi_graph_build SET digest='stale',lease_until=?,worker='other'"
                                + " WHERE tenant='t1'")
                .param(System.currentTimeMillis() + 60000)
                .update();
        GraphFaults.sync(job, "t1");
        assertThat(service.preview(scope, target).reason()).contains("尚未同步");
        db.sql("UPDATE bi_graph_build SET lease_until=0 WHERE tenant='t1'").update();
        GraphFaults.sync(job, "t1");
        assertThat(service.preview(scope, target).engine()).isEqualTo("neo4j");
    }
}
