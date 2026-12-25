package io.staffos.governance;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest(classes = GovernanceTestApp.class)
@AutoConfigureMockMvc
@ActiveProfiles({"dev", "governance-test"})
class GovernanceTest {
    @Autowired MockMvc mvc;

    private String token(String user) throws Exception {
        String body =
                mvc.perform(post("/api/v1/dev/token/" + user))
                        .andExpect(status().isOk())
                        .andReturn()
                        .getResponse()
                        .getContentAsString();
        return JsonPath.read(body, "$.token");
    }

    @Test
    void requestsWithoutAValidTokenAreRejected() throws Exception {
        mvc.perform(get("/api/v1/probe/x")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/v1/probe/x").header("Authorization", "Bearer not-a-token"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void tokensCarryTheScopeAndCallsAreAudited() throws Exception {
        GovernanceTestApp.AUDIT.clear();
        String t = token("alice");
        mvc.perform(get("/api/v1/probe/hello").header("Authorization", "Bearer " + t))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.userId").value("alice"))
                .andExpect(jsonPath("$.attributes.area[0]").value("华东"))
                .andExpect(jsonPath("$.clearance").value(1));
        mvc.perform(get("/api/v1/probe/missing").header("Authorization", "Bearer " + t))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("NOT_FOUND"));
        assertThat(GovernanceTestApp.AUDIT)
                .extracting(r -> r.user() + " " + r.action() + " " + r.target() + " " + r.outcome())
                .containsExactly("alice probe.echo hello ok", "alice probe.echo missing NOT_FOUND");
    }

    @Test
    void usersAreRateLimited() throws Exception {
        String t = token("bob");
        for (int i = 0; i < 5; i++) {
            mvc.perform(get("/api/v1/probe/x").header("Authorization", "Bearer " + t))
                    .andExpect(status().isOk());
        }
        mvc.perform(get("/api/v1/probe/x").header("Authorization", "Bearer " + t))
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.code").value("RATE_LIMITED"));
    }

    @Test
    void unknownDemoUsersGet404() throws Exception {
        mvc.perform(post("/api/v1/dev/token/mallory")).andExpect(status().isNotFound());
        mvc.perform(get("/api/v1/dev/users"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.sam.clearance").value(2));
    }
}
