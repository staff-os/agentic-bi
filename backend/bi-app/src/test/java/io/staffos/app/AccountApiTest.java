package io.staffos.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import io.staffos.common.Scope;
import io.staffos.common.directory.UserDirectory;
import io.staffos.common.directory.UserProfile;
import io.staffos.governance.security.LocalAccountStore;
import io.staffos.scheduler.ReportSchedule;
import io.staffos.scheduler.ReportScheduler;
import java.time.Clock;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.ResultActions;

class AccountApiTest extends ApiTestSupport {
    private static final String BASE = "/api/v1/accounts";
    private static final String OWN = "Own-Pass-2026";

    @Autowired JdbcClient jdbc;
    @Autowired UserDirectory directory;
    @Autowired LocalAccountStore accounts;
    @Autowired ReportScheduler scheduler;
    @Autowired Clock clock;

    /** Leaves the shared database with the built-in demo accounts only. */
    @AfterEach
    void cleanUp() {
        jdbc.sql("DELETE FROM local_account WHERE username LIKE 'acc.%'").update();
        jdbc.sql("DELETE FROM user_profile WHERE user_id LIKE 'acc.%'").update();
        jdbc.sql("DELETE FROM login_attempt").update();
        jdbc.sql(
                        "UPDATE local_account SET enabled = TRUE, roles = '[\"admin\"]' WHERE"
                                + " username = 'ada'")
                .update();
        jdbc.sql("UPDATE local_account SET enabled = TRUE WHERE username = 'admin'").update();
    }

    private ResultActions login(String user, String password) throws Exception {
        return mvc.perform(
                post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(
                                "{\"username\":\""
                                        + user
                                        + "\",\"password\":\""
                                        + password
                                        + "\"}"));
    }

    private String session(ResultActions login) throws Exception {
        return JsonPath.read(
                login.andExpect(status().isOk()).andReturn().getResponse().getContentAsString(),
                "$.token");
    }

    private String create(String admin, String user, String roles, int clearance) throws Exception {
        String body =
                mvc.perform(
                                json(
                                        post(BASE),
                                        admin,
                                        q(
                                                "{'username':'"
                                                        + user
                                                        + "','displayName':'王小明','email':'wang@example.com','roles':["
                                                        + roles
                                                        + "],'clearance':"
                                                        + clearance
                                                        + "}")))
                        .andExpect(status().isCreated())
                        .andExpect(jsonPath("$.account.temporaryPassword").value(true))
                        .andExpect(jsonPath("$.account.enabled").value(true))
                        .andReturn()
                        .getResponse()
                        .getContentAsString();
        assertThat(body).doesNotContain("$2a$", "passwordHash");
        return JsonPath.read(body, "$.password");
    }

    /** Signs in with the temporary password and replaces it; returns the resulting session. */
    private String activate(String user, String temporary) throws Exception {
        String first = session(login(user, temporary));
        return session(changePassword(first, temporary, OWN));
    }

    private ResultActions changePassword(String token, String from, String to) throws Exception {
        return mvc.perform(
                json(
                        post("/api/v1/auth/password"),
                        token,
                        "{\"currentPassword\":\"" + from + "\",\"newPassword\":\"" + to + "\"}"));
    }

    @Test
    void onlyAdministratorsManageAccounts() throws Exception {
        String sam = token("sam");
        mvc.perform(as(get(BASE + "/capabilities"), sam))
                .andExpect(jsonPath("$.canManage").value(false));
        mvc.perform(as(get(BASE), sam)).andExpect(status().isForbidden());
        mvc.perform(json(post(BASE), sam, q("{'username':'acc.x'}")))
                .andExpect(status().isForbidden());
        mvc.perform(json(put(BASE + "/bob"), sam, "{}")).andExpect(status().isForbidden());
        mvc.perform(json(put(BASE + "/bob/state"), sam, q("{'enabled':false}")))
                .andExpect(status().isForbidden());
        mvc.perform(as(post(BASE + "/bob/password"), sam)).andExpect(status().isForbidden());
        mvc.perform(as(delete(BASE + "/bob/lock"), sam)).andExpect(status().isForbidden());

        String ada = token("ada");
        mvc.perform(as(get(BASE + "/capabilities"), ada))
                .andExpect(jsonPath("$.canManage").value(true))
                .andExpect(jsonPath("$.roles[0]").value("viewer"))
                .andExpect(jsonPath("$.roles[5]").value("supply_analyst"));
        String all = body(as(get(BASE), ada));
        assertThat(all).doesNotContain("$2a$", "passwordHash");
        assertThat(JsonPath.<List<String>>read(all, "$[*].username"))
                .contains("admin", "ada", "sam");
        assertThat(JsonPath.<List<Boolean>>read(all, "$[?(@.username=='ada')].self"))
                .containsExactly(true);
    }

    @Test
    void aTemporaryPasswordOnlyLetsTheUserChooseTheirOwn() throws Exception {
        String temporary = create(token("ada"), "acc.wang", "'analyst'", 1);
        assertThat(temporary).hasSize(16);
        ResultActions in = login("acc.wang", temporary);
        in.andExpect(jsonPath("$.mustChangePassword").value(true));
        String first = session(in);

        mvc.perform(as(get("/api/v1/auth/me"), first))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.authMode").value("local"))
                .andExpect(jsonPath("$.mustChangePassword").value(true));
        mvc.perform(as(get("/api/v1/sessions"), first))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.details.reason").value("PASSWORD_CHANGE_REQUIRED"));

        changePassword(first, temporary, "short").andExpect(status().isBadRequest());
        changePassword(first, temporary, "密".repeat(25)).andExpect(status().isBadRequest());
        changePassword(first, temporary, "acc.wang").andExpect(status().isBadRequest());
        changePassword(first, temporary, temporary).andExpect(status().isBadRequest());
        String second = session(changePassword(first, temporary, OWN));

        mvc.perform(as(get("/api/v1/auth/me"), first)).andExpect(status().isUnauthorized());
        mvc.perform(as(get("/api/v1/sessions"), second)).andExpect(status().isOk());
        login("acc.wang", temporary).andExpect(status().isUnauthorized());
        login("ACC.Wang ", OWN)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.mustChangePassword").value(false));
    }

    @Test
    void newAccountsAreValidated() throws Exception {
        String ada = token("ada");
        for (String bad :
                List.of(
                        "{'username':'a b','displayName':'x','roles':['viewer'],'clearance':0}",
                        "{'username':'acc.bad','displayName':' ','roles':['viewer'],'clearance':0}",
                        "{'username':'acc.bad','displayName':'x','roles':[],'clearance':0}",
                        "{'username':'acc.bad','displayName':'x','roles':['root'],'clearance':0}",
                        "{'username':'acc.bad','displayName':'x','roles':['viewer'],'clearance':4}",
                        "{'username':'acc.bad','displayName':'x','email':'nope','roles':['viewer'],'clearance':0}")) {
            mvc.perform(json(post(BASE), ada, q(bad))).andExpect(status().isBadRequest());
        }
        create(ada, "acc.twice", "'viewer'", 0);
        String again =
                "{'username':'ACC.twice','displayName':'x','roles':['viewer'],'clearance':0}";
        mvc.perform(json(post(BASE), ada, q(again))).andExpect(status().isConflict());

        // Someone the identity provider signed in already owns this id and the data behind it.
        Scope other = new Scope("t1", "w1", "acc.sso", Set.of("viewer"), Map.of(), 0);
        directory.record(new UserProfile(other, "外部用户", null, clock.instant()));
        String taken = "{'username':'acc.sso','displayName':'x','roles':['viewer'],'clearance':0}";
        mvc.perform(json(post(BASE), ada, q(taken))).andExpect(status().isConflict());
    }

    @Test
    void roleChangesApplyToTheRunningSession() throws Exception {
        String ada = token("ada");
        String user = activate("acc.role", create(ada, "acc.role", "'viewer'", 0));
        mvc.perform(as(get(BASE + "/capabilities"), user))
                .andExpect(jsonPath("$.canManage").value(false));
        String draft = "{'displayName':'王工','email':'','roles':['admin','analyst'],'clearance':3}";
        mvc.perform(json(put(BASE + "/acc.role"), ada, q(draft)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.email").isEmpty());
        mvc.perform(as(get("/api/v1/auth/me"), user))
                .andExpect(jsonPath("$.displayName").value("王工"))
                .andExpect(jsonPath("$.clearance").value(3));
        mvc.perform(as(get(BASE + "/capabilities"), user))
                .andExpect(jsonPath("$.canManage").value(true));
        assertThat(directory.find("t1", "acc.role").orElseThrow().scope().isAdmin()).isTrue();
    }

    @Test
    void disablingEndsSessionsAndBackgroundWork() throws Exception {
        String ada = token("ada");
        String user = activate("acc.gone", create(ada, "acc.gone", "'analyst'", 1));
        Scope owner = accounts.findByUsername("t1", "acc.gone").orElseThrow().scope();
        assertThat(directory.find("t1", "acc.gone").orElseThrow().stale(clock.instant())).isFalse();

        mvc.perform(json(put(BASE + "/acc.gone/state"), ada, q("{'enabled':false}")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.enabled").value(false));
        mvc.perform(as(get("/api/v1/auth/me"), user)).andExpect(status().isUnauthorized());
        login("acc.gone", OWN).andExpect(status().isUnauthorized());
        assertThat(directory.find("t1", "acc.gone").orElseThrow().stale(clock.instant())).isTrue();

        ReportSchedule plan =
                scheduler.register(
                        new ReportSchedule(
                                "acc-plan",
                                "停用后的周报",
                                owner,
                                "weekly-report",
                                "0 0 9 * * MON",
                                "Asia/Shanghai",
                                Map.of(),
                                List.of("nobody@example.com"),
                                true,
                                clock.instant(),
                                List.of(),
                                List.of(),
                                ReportSchedule.Basis.OWNER,
                                List.of()));
        try {
            assertThat(scheduler.runNow(plan.id()).detail()).contains("创建人的账号已停用");
        } finally {
            scheduler.remove(plan.id());
        }

        mvc.perform(json(put(BASE + "/acc.gone/state"), ada, q("{'enabled':true}")))
                .andExpect(status().isOk());
        mvc.perform(as(get("/api/v1/auth/me"), user)).andExpect(status().isUnauthorized());
        login("acc.gone", OWN).andExpect(status().isOk());
    }

    @Test
    void resettingAPasswordEndsSessionsAndLiftsTheLock() throws Exception {
        String ada = token("ada");
        String user = activate("acc.reset", create(ada, "acc.reset", "'viewer'", 0));
        for (int i = 0; i < 5; i++) {
            login("acc.reset", "wrong-password").andExpect(status().isUnauthorized());
        }
        login("acc.reset", OWN).andExpect(status().isTooManyRequests());
        assertThat(
                        JsonPath.<List<Object>>read(
                                body(as(get(BASE), ada)),
                                "$[?(@.username=='acc.reset')].lockedUntil"))
                .doesNotContainNull()
                .hasSize(1);

        String reset = body(as(post(BASE + "/acc.reset/password"), ada));
        mvc.perform(as(get("/api/v1/auth/me"), user)).andExpect(status().isUnauthorized());
        login("acc.reset", OWN).andExpect(status().isUnauthorized());
        login("acc.reset", JsonPath.read(reset, "$.password"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.mustChangePassword").value(true));
    }

    @Test
    void anAdministratorCanLiftALock() throws Exception {
        String ada = token("ada");
        activate("acc.lock", create(ada, "acc.lock", "'viewer'", 0));
        for (int i = 0; i < 5; i++) {
            login("acc.lock", "wrong-password").andExpect(status().isUnauthorized());
        }
        login("acc.lock", OWN)
                .andExpect(status().isTooManyRequests())
                .andExpect(header().exists("Retry-After"))
                .andExpect(jsonPath("$.code").value("RATE_LIMITED"));
        mvc.perform(as(delete(BASE + "/acc.lock/lock"), ada))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.lockedUntil").isEmpty());
        login("acc.lock", OWN).andExpect(status().isOk());
    }

    @Test
    void anAdministratorAlwaysRemains() throws Exception {
        String ada = token("ada");
        mvc.perform(json(put(BASE + "/ada/state"), ada, q("{'enabled':false}")))
                .andExpect(status().isConflict());
        String demoted = "{'displayName':'平台管理员','roles':['viewer'],'clearance':3}";
        mvc.perform(json(put(BASE + "/ada"), ada, q(demoted))).andExpect(status().isConflict());
        mvc.perform(as(post(BASE + "/ada/password"), ada)).andExpect(status().isConflict());

        mvc.perform(json(put(BASE + "/admin/state"), ada, q("{'enabled':false}")))
                .andExpect(status().isOk());
        // An administrator from the identity provider may not remove the last built-in one either.
        jdbc.sql("UPDATE local_account SET roles = '[\"viewer\"]' WHERE username = 'ada'").update();
        jdbc.sql("UPDATE local_account SET enabled = TRUE WHERE username = 'admin'").update();
        mvc.perform(json(put(BASE + "/admin/state"), ada, q("{'enabled':false}")))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value("至少要保留一个可用的平台管理员账号"));
    }

    @Test
    void accountChangesAreAudited() throws Exception {
        create(token("ada"), "acc.audit", "'viewer'", 0);
        assertThat(
                        jdbc.sql(
                                        "SELECT COUNT(*) FROM audit_log WHERE action ="
                                                + " 'account.create' AND target = 'acc.audit' AND"
                                                + " user_id = 'ada' AND outcome = 'ok'")
                                .query(Long.class)
                                .single())
                .isEqualTo(1);
    }
}
