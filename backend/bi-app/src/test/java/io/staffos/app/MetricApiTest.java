package io.staffos.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import io.staffos.metrics.CaliberChange;
import io.staffos.metrics.DefaultPointer;
import io.staffos.metrics.MetricChangeStore;
import io.staffos.metrics.Replay;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Metric management over HTTP. The application context is shared, so these tests leave the model as
 * they found it: an approved change is rolled back, a composite metric is never approved.
 */
class MetricApiTest extends ApiTestSupport {
    @Autowired MetricChangeStore store;
    @Autowired JdbcClient db;

    private static final String REFUND_CHANGE =
            "{'definition':{'aggregation':{'fn':'SUM','field':'refund_amount'},"
                    + "'filters':[{'field':'is_test_account','op':'eq','values':[0]},"
                    + "{'field':'channel','op':'ne','values':['直播']}],"
                    + "'timeField':'dt','additivity':'ADDITIVE'},'reason':'直播退款另行核算'}";

    @Test
    void viewerOnlySeesMetricsTheyCanCompute() throws Exception {
        var guest = token("guest");
        for (String path :
                List.of("/api/v1/semantic/catalog", "/api/v1/analysis/fields", "/api/v1/metrics")) {
            String response = body(as(get(path), guest));
            var keys =
                    JsonPath.<List<String>>read(
                            response, path.endsWith("/metrics") ? "$[*].key" : "$.metrics[*].key");
            assertThat(keys).as(path).contains("order_cnt").doesNotContain("gmv", "refund_amount");
        }
        mvc.perform(as(get("/api/v1/metrics/gmv"), guest)).andExpect(status().isNotFound());
        assertThat(body(as(get("/api/v1/semantic/search?q=GMV"), guest))).doesNotContain("gmv");
        mvc.perform(
                        json(
                                post("/api/v1/query"),
                                guest,
                                q(
                                        "{'version':'semq/v1','metrics':[{'metric':'gmv'}],'time':{'range':{'relative':'last_week'}}}")))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("PERMISSION_DENIED"))
                .andExpect(jsonPath("$.details.field").doesNotExist());
    }

    @Test
    void everyoneReadsTheCatalogAndDetail() throws Exception {
        String alice = token("alice");
        List<String> keys = JsonPath.read(body(as(get("/api/v1/metrics"), alice)), "$[*].key");
        assertThat(keys).contains("gmv", "order_cnt").doesNotContain("stock_qty");
        String gmv = body(as(get("/api/v1/metrics/gmv"), alice));
        assertThat((String) JsonPath.read(gmv, "$.current.caliberId")).isEqualTo("gmv@v2");
        assertThat((String) JsonPath.read(gmv, "$.lineage.table")).isEqualTo("fct_trade_di");
        assertThat((Boolean) JsonPath.read(gmv, "$.actions.edit")).isFalse();
        assertThat((Object) JsonPath.read(gmv, "$.editor")).isNull();
        List<Object> trend = JsonPath.read(body(as(get("/api/v1/metrics/gmv/trend"), alice)), "$");
        assertThat(trend).hasSize(8);
        mvc.perform(as(get("/api/v1/metrics/stock_qty"), alice)).andExpect(status().isNotFound());
        mvc.perform(as(get("/api/v1/metrics/reviews"), alice)).andExpect(status().isForbidden());
        mvc.perform(json(post("/api/v1/metrics/gmv/changes"), alice, q(REFUND_CHANGE)))
                .andExpect(status().isForbidden());
    }

    @Test
    void aChangeIsReviewedByAnotherStewardThenRolledBack() throws Exception {
        String sam = token("sam");
        String ada = token("ada");
        String created =
                mvc.perform(
                                json(
                                        post("/api/v1/metrics/refund_amount/changes"),
                                        sam,
                                        q(REFUND_CHANGE)))
                        .andExpect(status().isCreated())
                        .andReturn()
                        .getResponse()
                        .getContentAsString();
        assertThat((String) JsonPath.read(created, "$.caliberId")).isEqualTo("refund_amount@v2");
        body(json(put("/api/v1/metrics/refund_amount/changes/2"), sam, q(REFUND_CHANGE)));
        String run =
                body(
                        json(
                                post("/api/v1/metrics/refund_amount/changes/2/replay"),
                                sam,
                                q("{'dimension':'channel'}")));
        assertThat((List<Object>) JsonPath.read(run, "$.weeks")).hasSize(8);
        assertThat((String) JsonPath.read(run, "$.dimension")).isEqualTo("channel");
        assertThat((Integer) JsonPath.read(run, "$.coverage.total")).isEqualTo(4);
        assertThat((Boolean) JsonPath.read(run, "$.coverage.truncated")).isFalse();

        String submitted = body(as(post("/api/v1/metrics/refund_amount/changes/2/submit"), sam));
        assertThat((String) JsonPath.read(submitted, "$.status")).isEqualTo("REVIEW");
        List<String> queue =
                JsonPath.read(body(as(get("/api/v1/metrics/reviews"), ada)), "$[*].caliberId");
        assertThat(queue).contains("refund_amount@v2");
        mvc.perform(as(post("/api/v1/metrics/refund_amount/changes/2/approve"), sam))
                .andExpect(status().isForbidden());

        String approved =
                body(
                        json(
                                post("/api/v1/metrics/refund_amount/changes/2/approve"),
                                ada,
                                q("{'comment':'同意'}")));
        assertThat((String) JsonPath.read(approved, "$.status")).isEqualTo("ACTIVE");
        mvc.perform(as(get("/api/v1/metrics/refund_amount/compare?left=1&right=2"), sam))
                .andExpect(status().isOk())
                .andExpect(
                        org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath(
                                        "$.weeks.length()")
                                .value(8));
        String detail = body(as(get("/api/v1/metrics/refund_amount"), sam));
        assertThat((String) JsonPath.read(detail, "$.current.caliberId"))
                .isEqualTo("refund_amount@v2");
        assertThat((Boolean) JsonPath.read(detail, "$.actions.rollback")).isTrue();
        List<String> titles = JsonPath.read(body(as(get("/api/v1/inbox"), sam)), "$[*].title");
        assertThat(titles).anyMatch(t -> t.contains("口径已更新为 refund_amount@v2"));

        mvc.perform(json(post("/api/v1/metrics/refund_amount/rollback"), sam, q("{'reason':''}")))
                .andExpect(status().isBadRequest());
        String back =
                body(
                        json(
                                post("/api/v1/metrics/refund_amount/rollback"),
                                sam,
                                q("{'reason':'测试完毕'}")));
        assertThat((String) JsonPath.read(back, "$.id")).isEqualTo("refund_amount@v1");

        // What a restart replays comes back from the database intact.
        CaliberChange stored = store.change("refund_amount@v2").orElseThrow();
        assertThat(stored.status()).isEqualTo(CaliberChange.Status.ACTIVE);
        assertThat(stored.definition().filters())
                .extracting(f -> f.values().get(0))
                .containsExactly(0, "直播");
        assertThat(stored.replay()).isNotNull();
        assertThat(stored.replay().weeks()).hasSize(8);
        assertThat(stored.reviewedBy()).isEqualTo("ada");
        assertThat(store.pointers())
                .filteredOn(p -> p.metric().equals("refund_amount"))
                .extracting(DefaultPointer::caliberId, DefaultPointer::reason)
                .containsExactly(org.assertj.core.groups.Tuple.tuple("refund_amount@v1", "测试完毕"));
    }

    @Test
    void aRunSavedBeforeTheUpgradeCanStillBeRead() throws Exception {
        String sam = token("sam");
        String change =
                "{'definition':{'aggregation':{'fn':'SUM','field':'order_cnt'},'filters':[],"
                        + "'timeField':'dt','additivity':'ADDITIVE'},'reason':'含测试账号'}";
        String path = "/api/v1/metrics/order_cnt/changes";
        mvc.perform(json(post(path), sam, q(change))).andExpect(status().isCreated());
        body(json(post(path + "/2/submit"), sam, q("{'dimension':'channel'}")));
        Replay current = store.change("order_cnt@v2").orElseThrow().replay();
        assertThat(current).isNotNull();
        assertThat(current.coverage()).isEqualTo(new Replay.Coverage(4, false));

        // 升级前保存的试算没有 coverage。
        String saved =
                db.sql("SELECT replay FROM metric_caliber_change WHERE caliber_id = ?")
                        .param("order_cnt@v2")
                        .query(String.class)
                        .single();
        String old = saved.replaceFirst(",?\"coverage\":\\{[^}]*}", "");
        assertThat(old).isNotEqualTo(saved).doesNotContain("coverage");
        db.sql("UPDATE metric_caliber_change SET replay = ? WHERE caliber_id = ?")
                .params(old, "order_cnt@v2")
                .update();
        Replay read = store.change("order_cnt@v2").orElseThrow().replay();
        assertThat(read).isNotNull();
        assertThat(read.coverage()).isNull();
        assertThat(read.weeks()).isEqualTo(current.weeks());
        assertThat(read.breakdown()).isEqualTo(current.breakdown());
        List<Object> shown =
                JsonPath.read(
                        body(as(get("/api/v1/metrics/order_cnt"), sam)),
                        "$.versions[?(@.version == 2)].replay.breakdown[*]");
        assertThat(shown).hasSize(4);

        body(as(post(path + "/2/withdraw"), sam));
        mvc.perform(as(delete(path + "/2"), sam)).andExpect(status().isNoContent());
    }

    @Test
    void aRejectedDraftCanBeDeleted() throws Exception {
        String sam = token("sam");
        String ada = token("ada");
        String change =
                "{'definition':{'aggregation':{'fn':'SUM','field':'order_cnt'},'filters':[],"
                        + "'timeField':'dt','additivity':'ADDITIVE'},'reason':'含测试账号'}";
        mvc.perform(json(post("/api/v1/metrics/order_cnt/changes"), sam, q(change)))
                .andExpect(status().isCreated());
        body(as(post("/api/v1/metrics/order_cnt/changes/2/submit"), sam));
        mvc.perform(
                        json(
                                post("/api/v1/metrics/order_cnt/changes/2/reject"),
                                ada,
                                q("{'comment':''}")))
                .andExpect(status().isBadRequest());
        String rejected =
                body(
                        json(
                                post("/api/v1/metrics/order_cnt/changes/2/reject"),
                                ada,
                                q("{'comment':'不能含测试账号'}")));
        assertThat((String) JsonPath.read(rejected, "$.status")).isEqualTo("DRAFT");
        mvc.perform(as(delete("/api/v1/metrics/order_cnt/changes/2"), ada))
                .andExpect(status().isForbidden());
        mvc.perform(as(delete("/api/v1/metrics/order_cnt/changes/2"), sam))
                .andExpect(status().isNoContent());
    }

    @Test
    void compositeMetricsArePreviewedAndCreatedForReview() throws Exception {
        String sam = token("sam");
        String metric =
                "{'metric':{'key':'api_aov','name':'接口客单价','expression':'gmv / order_cnt',"
                        + "'format':'currency','unit':'元','reason':'测试'},'dimension':'area'}";
        String preview = body(json(post("/api/v1/metrics/composites/preview"), sam, q(metric)));
        assertThat((List<Object>) JsonPath.read(preview, "$.breakdown")).isNotEmpty();
        mvc.perform(
                        json(
                                post("/api/v1/metrics/composites/preview"),
                                sam,
                                q(metric.replace("gmv / order_cnt", "gmv +"))))
                .andExpect(status().isBadRequest());
        mvc.perform(json(post("/api/v1/metrics/composites"), sam, q(metric)))
                .andExpect(status().isCreated());
        String detail = body(as(get("/api/v1/metrics/api_aov"), token("ada")));
        assertThat((String) JsonPath.read(detail, "$.type")).isEqualTo("composite");
        assertThat((Boolean) JsonPath.read(detail, "$.actions.review")).isTrue();
        mvc.perform(as(get("/api/v1/metrics/api_aov"), token("alice")))
                .andExpect(status().isNotFound());
        body(as(post("/api/v1/metrics/api_aov/changes/1/withdraw"), sam));
        mvc.perform(as(delete("/api/v1/metrics/api_aov/changes/1"), sam))
                .andExpect(status().isNoContent());
        mvc.perform(as(get("/api/v1/metrics/api_aov"), sam)).andExpect(status().isNotFound());
    }

    @Test
    void atomicMetricsAreOptionedPreviewedAndCreatedForReview() throws Exception {
        String sam = token("sam");
        String ada = token("ada");
        mvc.perform(as(get("/api/v1/metrics/atomics/options"), token("alice")))
                .andExpect(status().isForbidden());
        List<String> datasets =
                JsonPath.read(body(as(get("/api/v1/metrics/atomics/options"), sam)), "$[*].key");
        assertThat(datasets).contains("ds_trade");

        String metric =
                "{'metric':{'key':'api_net_gmv','name':'接口净成交额','dataset':'ds_trade',"
                        + "'format':'currency','unit':'元','polarity':'HIGHER_BETTER',"
                        + "'definition':{'aggregation':{'fn':'SUM','field':'pay_amount'},"
                        + "'filters':[{'field':'is_test_account','op':'eq','values':[0]}],"
                        + "'timeField':'dt','additivity':'ADDITIVE'},'reason':'测试新建原子指标'},"
                        + "'dimension':'area'}";
        String preview = body(json(post("/api/v1/metrics/atomics/preview"), sam, q(metric)));
        assertThat((List<Object>) JsonPath.read(preview, "$.breakdown")).isNotEmpty();
        mvc.perform(
                        json(
                                post("/api/v1/metrics/atomics/preview"),
                                sam,
                                q(metric.replace("ds_trade", "ds_missing"))))
                .andExpect(status().isBadRequest());

        mvc.perform(json(post("/api/v1/metrics/atomics"), sam, q(metric)))
                .andExpect(status().isCreated());
        String detail = body(as(get("/api/v1/metrics/api_net_gmv"), ada));
        assertThat((String) JsonPath.read(detail, "$.type")).isEqualTo("atomic");
        assertThat((String) JsonPath.read(detail, "$.lineage.dataset")).isEqualTo("ds_trade");
        assertThat((Boolean) JsonPath.read(detail, "$.actions.review")).isTrue();
        mvc.perform(as(get("/api/v1/metrics/api_net_gmv"), token("alice")))
                .andExpect(status().isNotFound());

        body(as(post("/api/v1/metrics/api_net_gmv/changes/1/withdraw"), sam));
        mvc.perform(as(delete("/api/v1/metrics/api_net_gmv/changes/1"), sam))
                .andExpect(status().isNoContent());
        mvc.perform(as(get("/api/v1/metrics/api_net_gmv"), sam)).andExpect(status().isNotFound());
    }
}
