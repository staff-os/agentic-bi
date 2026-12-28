package io.staffos.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import io.staffos.app.diagnostics.DataHealth;
import io.staffos.common.BiException;
import io.staffos.common.Scope;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.TestPropertySource;

@TestPropertySource(
        properties =
                "spring.datasource.url=jdbc:h2:mem:dataHealth;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH")
class DataHealthApiTest extends IsolatedApiTestSupport {
    @Autowired JdbcClient db;
    @Autowired DataHealth health;
    private static final String URL = "/api/v1/diagnostics/data-health";
    private static final Scope ADMIN = new Scope("t1", "w1", "ada", Set.of("admin"), Map.of(), 3);
    private static final String REFUND_CHANGE =
            "{'definition':{'aggregation':{'fn':'SUM','field':'refund_amount'},"
                    + "'filters':[{'field':'is_test_account','op':'eq','values':[0]},"
                    + "{'field':'channel','op':'ne','values':['直播']}],"
                    + "'timeField':'dt','additivity':'ADDITIVE'},'reason':'直播退款另行核算'}";

    private void await(BooleanSupplier done) throws Exception {
        for (int i = 0; i < 100; i++) {
            if (done.getAsBoolean()) {
                return;
            }
            Thread.sleep(50);
        }
        throw new AssertionError("观测记录未及时写入");
    }

    @Test
    void approvedSwitchAndRollbackRemainDistinctAndTenantBound() throws Exception {
        var sam = token("sam");
        var ada = token("ada");
        mvc.perform(as(get(URL), sam)).andExpect(status().isForbidden());
        mvc.perform(as(get(URL + "?hours=0"), ada)).andExpect(status().isBadRequest());
        assertThatThrownBy(() ->
                        health.report(
                                new Scope("t1", "w1", "sam", Set.of("data_steward"), Map.of(), 2),
                                24))
                .isInstanceOf(BiException.class);
        String base = "/api/v1/metrics/refund_amount";
        mvc.perform(json(post(base + "/changes"), sam, q(REFUND_CHANGE)))
                .andExpect(status().isCreated());
        mvc.perform(as(post(base + "/changes/2/submit"), sam)).andExpect(status().isOk());
        assertThat(health.report(ADMIN, 24).transitions()).isEmpty();
        mvc.perform(json(post(base + "/changes/2/approve"), ada, "{}")).andExpect(status().isOk());
        await(() ->
                db.sql("SELECT COUNT(*) FROM diagnostic_caliber").query(Integer.class).single()
                        == 1);
        var operation = health.report(ADMIN, 24).transitions().getFirst();
        assertThat(operation.previous()).isEqualTo(1);
        assertThat(operation.next()).isEqualTo(2);
        assertThat(operation.current()).isEqualTo(2);
        mvc.perform(json(post(base + "/rollback"), sam, q("{'reason':'测试恢复原口径'}")))
                .andExpect(status().isOk());
        await(() ->
                db.sql("SELECT COUNT(*) FROM diagnostic_caliber").query(Integer.class).single()
                        == 2);
        var after = health.report(ADMIN, 168).transitions();
        assertThat(after).hasSize(2);
        assertThat(after).allMatch(s -> s.current() == 1);
        assertThat(after).anyMatch(s -> s.rollback() && s.previous() == 2 && s.next() == 1);
        var other = new Scope("t2", "w1", "ada", Set.of("admin"), Map.of(), 3);
        assertThat(health.report(other, 24).transitions()).isEmpty();
        assertThat(body(as(get(URL), ada))).doesNotContain("另行核算", "测试恢复原口径", "is_test_account");
    }

    @Test
    void delayCoverageAndPartialDashboardAreObservableWithoutRequery() throws Exception {
        var ada = token("ada");
        var alice = token("alice");
        String created = body(json(post("/api/v1/dashboards"), alice, q("{'title':'诊断测试看板'}")));
        String id = JsonPath.read(created, "$.id");
        String url = "/api/v1/dashboards/" + id;
        String widget =
                q(
                        "{'kind':'kpi','query':{'version':'semq/v1','metrics':['gmv'],'time':{'range':{'relative':'last_week'}}}}");
        body(json(post(url + "/widgets"), alice, widget));
        String view = body(json(post(url + "/widgets"), alice, widget));
        String versionUrl = url + "/publish?version=" + JsonPath.<Integer>read(view, "$.version");
        String published = body(as(post(versionUrl), alice));
        List<String> widgets = JsonPath.read(published, "$.published.widgets[*].id");
        String batch = "0123456789abcdef0123456789abcdef";
        String path = url + "/widgets/";
        mvc.perform(
                        json(post(path + widgets.getFirst() + "/data"), alice, "{}")
                                .header("X-BI-Load", batch))
                .andExpect(status().isOk());
        mvc.perform(
                        json(
                                        post(path + widgets.getLast() + "/data"),
                                        alice,
                                        q("{'dimensions':{'province':['广东']}}"))
                                .header("X-BI-Load", batch))
                .andExpect(status().isBadRequest());
        await(() ->
                db.sql("SELECT COUNT(*) FROM diagnostic_widget WHERE dashboard_id=?")
                                .param(id)
                                .query(Integer.class)
                                .single()
                        == 2);
        var board = health.report(ADMIN, 24).boards().getFirst();
        assertThat(board.partial()).isOne();
        assertThat(board.requests()).isEqualTo(2);
        assertThat(board.batches()).isOne();
        assertThat(board.errors()).isOne();
        assertThat(board.lastMs()).isGreaterThanOrEqualTo(board.firstMs());
        assertThat(
                        health.report(
                                        new Scope("t2", "w1", "ada", Set.of("admin"), Map.of(), 3),
                                        24)
                                .boards())
                .isEmpty();
        var ds = "/api/v1/freshness/datasets/ds_trade";
        mvc.perform(as(post(ds + "/check"), ada)).andExpect(status().isOk());
        // 06:00 前应到日仍是前天。让检查落在两种时刻都覆盖的业务日，避免凌晨误判。
        db.sql("UPDATE dataset_freshness SET latest=? WHERE dataset='ds_trade'")
                .param(LocalDate.of(2026, 12, 13))
                .update();
        String one = "/api/v1/quality/datasets/ds_trade";
        mvc.perform(json(put(one), ada, q("{'enabled':true,'keys':['channel']}")))
                .andExpect(status().isOk());
        var previous =
                health.report(ADMIN, 168).datasets().stream()
                        .filter(x -> "ds_trade".equals(x.key()))
                        .findFirst()
                        .orElseThrow();
        assertThat(previous.ruleVersion()).isPositive();
        assertThat(previous.outcome()).isEqualTo("FAIL");
        assertThat(previous.coverage()).isEqualTo("PARTIAL");
        // 回拨隔离库中的水位模拟迟到，按原规则判断，不改业务行或系统日期。
        db.sql("UPDATE dataset_freshness SET latest=? WHERE dataset='ds_trade'")
                .param(LocalDate.of(2020, 1, 1))
                .update();
        var late =
                health.report(ADMIN, 24).datasets().stream()
                        .filter(x -> "ds_trade".equals(x.key()))
                        .findFirst()
                        .orElseThrow();
        assertThat(late.freshness()).isEqualTo("LATE");
        assertThat(body(as(get(ds + "/impact"), ada))).contains(id);
        db.sql(
                        "UPDATE dataset_quality SET next_seq=next_seq+1 WHERE tenant='t1' AND"
                                + " dataset='ds_trade'")
                .update();
        var pending =
                health.report(ADMIN, 24).datasets().stream()
                        .filter(x -> "ds_trade".equals(x.key()))
                        .findFirst()
                        .orElseThrow();
        assertThat(pending.outcome()).isEqualTo("UNKNOWN");
        assertThat(body(as(get(URL), ada)))
                .contains("诊断测试看板")
                .doesNotContain("广东", "alice", "fct_trade_di", batch, "is_test_account");
    }
}
