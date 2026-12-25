package io.staffos.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import io.staffos.agent.DatasetChoices.Mode;
import io.staffos.agent.DatasetPicker.Decision;
import io.staffos.agent.DatasetPicker.Status;
import io.staffos.agent.event.SessionEvent;
import io.staffos.app.intelligence.AnalysisRatings;
import io.staffos.app.intelligence.AnalysisRatings.AnalysisRating;
import io.staffos.app.intelligence.AnalysisRatings.Rating;
import io.staffos.app.intelligence.AutomationAdmissions;
import io.staffos.app.intelligence.AutomationAdmissions.Capability;
import io.staffos.app.intelligence.DatasetChoiceRuntime;
import io.staffos.common.Scope;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.TestPropertySource;

/** 自动化能力的启用条件、管理员确认、并发修改、自动退回和租户隔离。 */
@TestPropertySource(
        properties =
                "spring.datasource.url=jdbc:h2:mem:automation;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH;DB_CLOSE_DELAY=-1")
class AutomationApiTest extends ApiTestSupport {
    private static final String BASE = "/api/v1/automation";
    private static final String CHOICE = BASE + "/admissions/DATASET_CHOICE";
    private static final String ALERT = BASE + "/admissions/ALERT_ANALYSIS";
    private static final String TENANT = "t1";

    @Autowired JdbcClient db;
    @Autowired Clock clock;
    @Autowired DatasetChoiceRuntime runtime;
    @Autowired AnalysisRatings ratings;
    @Autowired AutomationAdmissions admissions;

    private int seq;

    @BeforeEach
    void clean() {
        for (String table :
                List.of(
                        "automation_admission",
                        "automation_evaluation",
                        "dataset_choice_mode",
                        "dataset_choice_decision",
                        "alert_analysis",
                        "inbox_message")) {
            db.sql("DELETE FROM " + table).update();
        }
        for (String tenant : List.of(TENANT, "t2")) {
            if (db.sql("SELECT COUNT(*) FROM chat_session WHERE id=?")
                            .param("s-" + tenant)
                            .query(Integer.class)
                            .single()
                    == 0) {
                db.sql(
                                "INSERT INTO chat_session(id,tenant,owner,title,created_at)"
                                        + " VALUES(?,?,'sam','x',?)")
                        .params("s-" + tenant, tenant, Timestamp.from(clock.instant()))
                        .update();
            }
        }
    }

    /** 影子模式下 {@code n} 次比较，前 {@code wrong} 次不一致，最早一次在 {@code days} 天前。 */
    private void compared(String tenant, int n, int wrong, int days) {
        for (int i = 0; i < n; i++) {
            Instant at = clock.instant().minus(Duration.ofDays(i == 0 ? days : 0));
            db.sql(
                            "INSERT INTO dataset_choice_decision"
                                    + "(tenant,session_id,seq,mode,decision,happened_at,agreed)"
                                    + " VALUES(?,?,?,'SHADOW','PICKED',?,?)")
                    .params(tenant, "s-" + tenant, ++seq, Timestamp.from(at), i >= wrong)
                    .update();
        }
    }

    private void analyzed(String tenant, String user, int n, String verdict, String rating) {
        for (int i = 0; i < n; i++) {
            Timestamp at = Timestamp.from(clock.instant().minus(Duration.ofDays(15)));
            db.sql(
                            "INSERT INTO alert_analysis"
                                    + "(tenant,user_id,finding,made_on,result,created_at,verdict,"
                                    + "rating,rated_at) VALUES(?,?,?,CURRENT_DATE,'x',?,?,?,?)")
                    .params(
                            tenant,
                            user,
                            "f" + ++seq,
                            at,
                            verdict,
                            rating,
                            rating == null ? null : at)
                    .update();
        }
    }

    private void evaluation(String kind, String reference, int total, int failed, int wrong)
            throws Exception {
        mvc.perform(
                        json(
                                post(BASE + "/evaluations"),
                                token("ada"),
                                draft(kind, reference, total, failed, wrong)))
                .andExpect(status().isOk());
    }

    private static String draft(String kind, String reference, int total, int failed, int wrong) {
        return q(
                "{'kind':'%s','reference':'%s','total':%d,'failed':%d,'wrong':%d}"
                        .formatted(kind, reference, total, failed, wrong));
    }

    private static String to(String state, long revision, boolean acknowledged) {
        return q(
                "{'state':'%s','revision':%d,'revalidate':false,'acknowledged':%s}"
                        .formatted(state, revision, acknowledged));
    }

    private Map<String, Object> view(Capability c) throws Exception {
        return list(
                        body(as(get(BASE + "/admissions"), token("ada"))),
                        "$.capabilities[?(@.capability=='" + c + "')]")
                .getFirst();
    }

    private Map<String, Object> condition(Capability c, String key) throws Exception {
        return list(
                        body(as(get(BASE + "/admissions"), token("ada"))),
                        "$.capabilities[?(@.capability=='"
                                + c
                                + "')].conditions[?(@.key=='"
                                + key
                                + "')]")
                .getFirst();
    }

    @Test
    void datasetChoiceIsReadyOnlyWhenEveryConditionHolds() throws Exception {
        assertThat(view(Capability.DATASET_CHOICE))
                .containsEntry("state", "OBSERVING")
                .containsEntry("ready", false);
        compared(TENANT, 58, 0, 13);
        assertThat(condition(Capability.DATASET_CHOICE, "agreement"))
                .containsEntry("met", false)
                .containsEntry("missing", 1);
        assertThat(condition(Capability.DATASET_CHOICE, "days")).containsEntry("met", false);
        compared(TENANT, 1, 0, 14);
        assertThat(condition(Capability.DATASET_CHOICE, "agreement")).containsEntry("met", true);
        assertThat(condition(Capability.DATASET_CHOICE, "days")).containsEntry("met", true);
        assertThat(view(Capability.DATASET_CHOICE)).containsEntry("ready", false);

        evaluation("DATASET_BLIND", "pack-1", 93, 1, 1);
        assertThat(condition(Capability.DATASET_CHOICE, "blind")).containsEntry("met", true);
        assertThat(condition(Capability.DATASET_CHOICE, "wrong")).containsEntry("met", false);
        // 同一套题的第二次成绩不收。
        mvc.perform(
                        json(
                                post(BASE + "/evaluations"),
                                token("ada"),
                                draft("DATASET_BLIND", "pack-1", 93, 0, 0)))
                .andExpect(status().isConflict());
        evaluation("DATASET_BLIND", "pack-2", 60, 0, 0);
        assertThat(view(Capability.DATASET_CHOICE)).containsEntry("ready", true);

        // 达标不会自动启用。
        assertThat(runtime.mode(TENANT)).isEqualTo(Mode.SHADOW);
        mvc.perform(json(put(CHOICE), token("ada"), to("ENABLED", 0, false)))
                .andExpect(status().isOk());
        assertThat(runtime.mode(TENANT)).isEqualTo(Mode.ACTIVE);
        assertThat(db.sql("SELECT evidence FROM automation_admission").query(String.class).single())
                .contains("agreement", "59")
                .doesNotContain("s-t1", "pack");
    }

    @Test
    void unmetConditionsNeedAnAcknowledgement() throws Exception {
        mvc.perform(json(put(CHOICE), token("ada"), to("ENABLED", 0, false)))
                .andExpect(status().isBadRequest());
        assertThat(runtime.mode(TENANT)).isEqualTo(Mode.SHADOW);
        mvc.perform(json(put(CHOICE), token("ada"), to("ENABLED", 0, true)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.capabilities[0].state").value("ENABLED"))
                .andExpect(jsonPath("$.capabilities[0].ready").value(false));
        // 原来的接口切换后，这里显示实际生效的模式。
        mvc.perform(
                        json(
                                put("/api/v1/semantic/dataset-choice"),
                                token("ada"),
                                q("{'mode':'OFF','revision':1}")))
                .andExpect(status().isOk());
        assertThat(view(Capability.DATASET_CHOICE)).containsEntry("state", "OFF");
        mvc.perform(json(put(ALERT), token("ada"), to("OFF", 0, true)))
                .andExpect(status().isBadRequest());
    }

    @Test
    void onlyAdministratorsChangeAnything() throws Exception {
        for (String user : List.of("sam", "alice")) {
            String token = token(user);
            mvc.perform(as(get(BASE + "/admissions"), token))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.canManage").value(false));
            mvc.perform(json(put(CHOICE), token, to("ENABLED", 0, true)))
                    .andExpect(status().isForbidden());
            mvc.perform(
                            json(
                                    post(BASE + "/evaluations"),
                                    token,
                                    draft("DATASET_BLIND", "pack-1", 60, 0, 0)))
                    .andExpect(status().isForbidden());
        }
        for (String bad :
                List.of(
                        draft("DATASET_BLIND", "pack-1", 0, 0, 0),
                        draft("DATASET_BLIND", "pack-1", 10, 11, 0),
                        draft("DATASET_BLIND", "pack-1", 10, 1, 2),
                        draft("ALERT_REPLAY", "replay-1", 10, 2, 1),
                        draft("ALERT_REPLAY", "a b", 10, 0, 0))) {
            mvc.perform(json(post(BASE + "/evaluations"), token("ada"), bad))
                    .andExpect(status().isBadRequest());
        }
    }

    @Test
    void concurrentChangesSucceedOnce() throws Exception {
        String ada = token("ada");
        Callable<Integer> change =
                () ->
                        mvc.perform(json(put(CHOICE), ada, to("ENABLED", 0, true)))
                                .andReturn()
                                .getResponse()
                                .getStatus();
        try (var pool = Executors.newFixedThreadPool(4)) {
            List<Integer> codes =
                    pool.invokeAll(List.of(change, change, change, change)).stream()
                            .map(f -> f.resultNow())
                            .sorted()
                            .toList();
            assertThat(codes).containsExactly(200, 409, 409, 409);
        }
        assertThat(
                        db.sql("SELECT COUNT(*) FROM automation_admission")
                                .query(Integer.class)
                                .single())
                .isOne();
        assertThat(db.sql("SELECT COUNT(*) FROM dataset_choice_mode").query(Integer.class).single())
                .isOne();
    }

    /** 系统选用一次，再由用户换掉。 */
    private void switched() {
        observe(Status.PICKED, null);
        observe(Status.NONE, "other");
    }

    private void observe(Status status, String chosen) {
        runtime.observe(
                new SessionEvent("s-t1", ++seq, "answer", Map.of(), clock.instant()),
                Mode.ACTIVE,
                new Decision(status, List.of()),
                chosen);
    }

    @Test
    void threeSwitchesPutDatasetChoiceBackAndTellTheAdministrator() throws Exception {
        token("ada");
        compared(TENANT, 59, 0, 20);
        mvc.perform(json(put(CHOICE), token("ada"), to("ENABLED", 0, true)))
                .andExpect(status().isOk());
        switched();
        observe(Status.PICKED, null);
        switched();
        assertThat(runtime.mode(TENANT)).isEqualTo(Mode.ACTIVE);
        assertThat(view(Capability.DATASET_CHOICE).get("recent").toString())
                .contains("checked=3", "failed=2");
        switched();
        assertThat(runtime.mode(TENANT)).isEqualTo(Mode.SHADOW);
        assertThat(view(Capability.DATASET_CHOICE))
                .containsEntry("state", "OBSERVING")
                .containsEntry("returned", true)
                .containsEntry("actor", "system")
                .containsEntry("revision", 2);
        // 观察重新计时，之前的一致记录不再算数。
        assertThat(condition(Capability.DATASET_CHOICE, "agreement")).containsEntry("samples", 0);
        assertThat(
                        db.sql("SELECT user_id FROM inbox_message WHERE title LIKE '%已自动退回%'")
                                .query(String.class)
                                .list())
                .contains("ada")
                .doesNotContain("sam", "alice");
        // 退回之后再有人换数据，不会重复退回。
        switched();
        assertThat(view(Capability.DATASET_CHOICE)).containsEntry("revision", 2);
    }

    @Test
    void oldSwitchesDropOutOfTheWindow() throws Exception {
        mvc.perform(json(put(CHOICE), token("ada"), to("ENABLED", 0, true)))
                .andExpect(status().isOk());
        switched();
        switched();
        for (int i = 0; i < 50; i++) {
            observe(Status.PICKED, null);
        }
        switched();
        assertThat(runtime.mode(TENANT)).isEqualTo(Mode.ACTIVE);
    }

    @Test
    void ratingsDecideWhetherNewAlertsAreAnalyzedByDefault() throws Exception {
        String capabilities = "/api/v1/monitor/capabilities";
        mvc.perform(as(get(capabilities), token("sam")))
                .andExpect(jsonPath("$.analyzeByDefault").value(false));
        analyzed(TENANT, "alice", 92, "CONCLUDED", "ACCURATE");
        analyzed(TENANT, "alice", 1, "CONCLUDED", "INACCURATE");
        analyzed(TENANT, "alice", 23, "REJECTED", null);
        analyzed(TENANT, "alice", 5, "FLAT", null);
        assertThat(condition(Capability.ALERT_ANALYSIS, "rating")).containsEntry("met", true);
        assertThat(condition(Capability.ALERT_ANALYSIS, "rejected"))
                .containsEntry("samples", 116)
                .containsEntry("met", true);
        evaluation("ATTRIBUTION_CASES", "cases-21", 21, 0, 0);
        evaluation("ALERT_REPLAY", "replay-1", 40, 2, 0);
        assertThat(view(Capability.ALERT_ANALYSIS)).containsEntry("ready", true);
        analyzed(TENANT, "alice", 1, "REJECTED", null);
        assertThat(condition(Capability.ALERT_ANALYSIS, "rejected")).containsEntry("met", false);
        evaluation("ALERT_REPLAY", "replay-2", 39, 2, 0);
        assertThat(condition(Capability.ALERT_ANALYSIS, "replay")).containsEntry("met", false);

        mvc.perform(json(put(ALERT), token("ada"), to("ENABLED", 0, true)))
                .andExpect(status().isOk());
        mvc.perform(as(get(capabilities), token("sam")))
                .andExpect(jsonPath("$.analyzeByDefault").value(true));
        // 启用之前的评价不计入警戒线。
        Scope alice = new Scope(TENANT, "w", "alice", Set.of(), Map.of(), 0);
        List<String> findings =
                db.sql("SELECT finding FROM alert_analysis WHERE verdict='CONCLUDED' LIMIT 3")
                        .query(String.class)
                        .list();
        for (String finding : findings) {
            assertThat(admissions.enabled(TENANT, Capability.ALERT_ANALYSIS)).isTrue();
            ratings.rate(alice, finding, new AnalysisRating(Rating.INACCURATE));
        }
        assertThat(admissions.enabled(TENANT, Capability.ALERT_ANALYSIS)).isFalse();
        assertThat(view(Capability.ALERT_ANALYSIS)).containsEntry("returned", true);
        mvc.perform(as(get(capabilities), token("sam")))
                .andExpect(jsonPath("$.analyzeByDefault").value(false));
    }

    @Test
    void revalidationDiscardsEarlierEvidence() throws Exception {
        compared(TENANT, 59, 0, 20);
        evaluation("DATASET_BLIND", "pack-1", 60, 0, 0);
        assertThat(view(Capability.DATASET_CHOICE)).containsEntry("ready", true);
        mvc.perform(json(put(CHOICE), token("ada"), to("ENABLED", 0, false)))
                .andExpect(status().isOk());
        mvc.perform(
                        json(
                                put(CHOICE),
                                token("ada"),
                                q("{'revision':1,'revalidate':true,'acknowledged':false}")))
                .andExpect(status().isOk());
        assertThat(runtime.mode(TENANT)).isEqualTo(Mode.SHADOW);
        for (String key : List.of("blind", "wrong", "agreement", "days")) {
            assertThat(condition(Capability.DATASET_CHOICE, key))
                    .as(key)
                    .containsEntry("met", false);
        }
    }

    @Test
    void tenantsNeitherShareEvidenceNorState() throws Exception {
        compared("t2", 59, 0, 20);
        analyzed("t2", "eve", 59, "CONCLUDED", "ACCURATE");
        Scope other = new Scope("t2", "w", "eve", Set.of(Scope.ADMIN), Map.of(), 3);
        admissions.record(
                other,
                new AutomationAdmissions.EvaluationDraft(
                        AutomationAdmissions.EvaluationKind.DATASET_BLIND, "pack-1", 60, 0, 0));
        admissions.change(
                other,
                Capability.DATASET_CHOICE,
                new AutomationAdmissions.AdmissionChange(
                        0L, AutomationAdmissions.State.ENABLED, false, false));
        assertThat(runtime.mode("t2")).isEqualTo(Mode.ACTIVE);
        assertThat(runtime.mode(TENANT)).isEqualTo(Mode.SHADOW);
        for (Capability c : Capability.values()) {
            String shown = JsonPath.parse(view(c)).jsonString();
            assertThat(shown).doesNotContain("eve", "59/59", "60/60");
        }
        // 两个租户可以各自登记同一套材料。
        evaluation("DATASET_BLIND", "pack-1", 60, 1, 0);
    }
}
