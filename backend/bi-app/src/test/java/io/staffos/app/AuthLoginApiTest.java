package io.staffos.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;

class AuthLoginApiTest extends ApiTestSupport {

    @Test
    void loginIssuesJwtAndRejectsBadCredentials() throws Exception {
        String body =
                mvc.perform(
                                post("/api/v1/auth/login")
                                        .contentType(MediaType.APPLICATION_JSON)
                                        .content(
                                                q(
                                                        "{'username':'admin','password':'Admin@123456'}")))
                        .andExpect(status().isOk())
                        .andExpect(jsonPath("$.userId").value("admin"))
                        .andExpect(jsonPath("$.displayName").value("系统管理员"))
                        .andExpect(jsonPath("$.clearance").value(3))
                        .andReturn()
                        .getResponse()
                        .getContentAsString();
        String tok = JsonPath.read(body, "$.token");
        assertThat(tok).isNotBlank();

        mvc.perform(as(get("/api/v1/auth/me"), tok))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.userId").value("admin"))
                .andExpect(jsonPath("$.displayName").value("系统管理员"))
                .andExpect(jsonPath("$.authMode").value("local"));

        mvc.perform(
                        post("/api/v1/auth/login")
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(q("{'username':'admin','password':'wrong-password'}")))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));

        mvc.perform(
                        post("/api/v1/auth/login")
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(q("{'username':'nonexistent','password':'Admin@123456'}")))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));
    }

    @Test
    void userCanChangeOwnPassword() throws Exception {
        String loginBody =
                mvc.perform(
                                post("/api/v1/auth/login")
                                        .contentType(MediaType.APPLICATION_JSON)
                                        .content(
                                                q(
                                                        "{'username':'guest','password':'Admin@123456'}")))
                        .andExpect(status().isOk())
                        .andReturn()
                        .getResponse()
                        .getContentAsString();
        String tok = JsonPath.read(loginBody, "$.token");

        mvc.perform(
                        json(
                                post("/api/v1/auth/password"),
                                tok,
                                q("{'currentPassword':'wrong-old','newPassword':'NewPass@2026'}")))
                .andExpect(status().isBadRequest());

        String changed =
                mvc.perform(
                                json(
                                        post("/api/v1/auth/password"),
                                        tok,
                                        q(
                                                "{'currentPassword':'Admin@123456','newPassword':'NewPass@2026'}")))
                        .andExpect(status().isOk())
                        .andReturn()
                        .getResponse()
                        .getContentAsString();
        String next = JsonPath.read(changed, "$.token");
        mvc.perform(as(get("/api/v1/auth/me"), tok)).andExpect(status().isUnauthorized());
        mvc.perform(as(get("/api/v1/auth/me"), next)).andExpect(status().isOk());

        mvc.perform(
                        post("/api/v1/auth/login")
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(q("{'username':'guest','password':'NewPass@2026'}")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.userId").value("guest"));

        // Restore default password so other tests remain unaffected.
        mvc.perform(
                        json(
                                post("/api/v1/auth/password"),
                                next,
                                q(
                                        "{'currentPassword':'NewPass@2026','newPassword':'Admin@123456'}")))
                .andExpect(status().isOk());
    }
}
