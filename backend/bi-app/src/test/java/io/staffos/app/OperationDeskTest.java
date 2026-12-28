package io.staffos.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import io.staffos.app.diagnostics.OperationAnalytics.Filter;
import io.staffos.app.diagnostics.OperationDesk;
import io.staffos.common.BiException;
import io.staffos.common.Scope;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.TestPropertySource;

@TestPropertySource(
        properties = {
            "BI_RELEASE_ID=release-2",
            "BI_ROLLOUT_ID=canary-17",
            "spring.datasource.url=jdbc:h2:mem:p1desk;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH"
        })
class OperationDeskTest extends IsolatedApiTestSupport {
    private static final String ROOT = "/api/v1/diagnostics/";
    private static final String OVERVIEW = ROOT + "overview";
    @Autowired OperationDesk desk;
    @Autowired JdbcClient db;
    private final Scope admin = new Scope("t1", "w", "ada", Set.of("admin"), Map.of(), 3);

    @Test
    void cannotRateWithoutEvidenceOrCrossTenants() throws Exception {
        String alice = token("alice");
        String ada = token("ada");
        mvc.perform(as(get(OVERVIEW), alice)).andExpect(status().isForbidden());
        mvc.perform(as(get(OVERVIEW + "?hours=25"), ada)).andExpect(status().isBadRequest());
        String sid = JsonPath.read(body(json(post("/api/v1/sessions"), alice, "{}")), "$.id");
        String url = "/api/v1/sessions/" + sid;
        String id =
                JsonPath.read(
                        body(json(post(url + "/messages"), alice, q("{'text':'上周各大区GMV'}"))),
                        "$.operationId");
        for (int i = 0; i < 250; i++) {
            var current = desk.overview(admin, 24, Filter.ALL, 0).current();
            if (current.eligible() == 1) {
                break;
            }
            Thread.sleep(100);
        }
        mvc.perform(as(get(ROOT + "releases"), alice)).andExpect(status().isForbidden());
        mvc.perform(as(get(ROOT + "releases?hours=47"), ada)).andExpect(status().isBadRequest());
        assertThat(body(as(get(ROOT + "releases"), ada)))
                .contains("release-2", "canary-17")
                .doesNotContain("alice", id, sid, "上周", "GMV");
        var report = desk.releases(admin, 24);
        assertThat(report.unattributed()).isZero();
        assertThat(report.releases().getFirst().overall().counts().total()).isOne();
        assertThat(report.releases().getFirst().analysis().counts().total()).isZero();
        var initial = desk.overview(admin, 24, Filter.REVIEW, 0);
        assertThat(initial.current().eligible()).isOne();
        assertThat(initial.current().questions()).isOne();
        assertThat(initial.current().unknown()).isOne();
        assertThat(initial.current().reviewed()).isZero();
        assertThat(initial.items().getFirst().id()).isEqualTo(id);
        assertThat(initial.items().getFirst().version()).isPositive();
        var other = new Scope("t2", "w", "ada", Set.of("admin"), Map.of(), 3);
        assertThat(desk.overview(other, 24, Filter.ALL, 0).current().total()).isZero();
        assertThat(desk.releases(other, 24).releases()).isEmpty();
        var action = ROOT + "operations/" + id + "/followup";
        String wrong = q("{'revision':0,'decision':'WRONG','basis':'OWNER_CHECK'}");
        mvc.perform(json(post(action), alice, wrong)).andExpect(status().isForbidden());
        assertThatThrownBy(() ->
                        desk.record(
                                other,
                                java.util.UUID.fromString(id),
                                new OperationDesk.OperationFollowup(
                                        0,
                                        OperationDesk.OperationDecision.WRONG,
                                        OperationDesk.OperationBasis.OWNER_CHECK)))
                .isInstanceOf(BiException.class);
        mvc.perform(json(post(action), ada, wrong.replace("OWNER_CHECK", "NO_EVIDENCE")))
                .andExpect(status().isBadRequest());
        mvc.perform(json(post(action), ada, wrong)).andExpect(status().isNoContent());
        mvc.perform(json(post(action), ada, wrong)).andExpect(status().isConflict());
        var after = desk.overview(admin, 24, Filter.WRONG, 0);
        assertThat(after.current().wrong()).isOne();
        assertThat(after.current().open()).isOne();
        assertThat(after.current().reviewed()).isOne();
        mvc.perform(
                        json(
                                post(action),
                                ada,
                                q("{'revision':0,'decision':'CLAIM','basis':'INVESTIGATING'}")))
                .andExpect(status().isNoContent());
        mvc.perform(
                        json(
                                post(action),
                                ada,
                                q(
                                        "{'revision':1,'decision':'CLOSED','basis':'VERIFIED_RECOVERY'}")))
                .andExpect(status().isNoContent());
        assertThat(desk.overview(admin, 24, Filter.OPEN, 0).matched()).isZero();
        assertThat(body(as(get(OVERVIEW), ada)))
                .contains(id)
                .doesNotContain("上周", "GMV", "alice", sid, "warehouse", "ds_trade");
        assertThat(desk.overview(admin, 24, Filter.ALL, 1).items()).isEmpty();
        db.sql("DELETE FROM operation_diagnostic WHERE tenant=? AND id=?")
                .params("t1", id)
                .update();
        var recovered = desk.overview(admin, 24, Filter.ALL, 0).current();
        assertThat(recovered.missingProjection()).isOne();
        assertThat(recovered.total()).isOne();
        mvc.perform(as(delete(url), alice)).andExpect(status().isNoContent());
        assertThat(desk.overview(admin, 24, Filter.ALL, 0).current().total()).isZero();
        assertThat(db.sql("SELECT COUNT(*) FROM operation_followup").query(Integer.class).single())
                .isZero();
    }
}
