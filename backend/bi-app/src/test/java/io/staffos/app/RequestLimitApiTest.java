package io.staffos.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;

@TestPropertySource(
        properties = {
            "spring.datasource.url=jdbc:h2:mem:requestLimit;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH",
            "bi.limits.requests-by-group.history=1",
            "bi.limits.requests-by-group.workspace=1",
            "bi.limits.requests-by-group.question=1",
            "bi.limits.requests-by-group.stream=1"
        })
class RequestLimitApiTest extends IsolatedApiTestSupport {
    private String session(String user) throws Exception {
        String id = JsonPath.read(body(json(post("/api/v1/sessions"), user, "{}")), "$.id");
        return "/api/v1/sessions/" + id;
    }

    @Test
    void historyPressureDoesNotBlockNewQuestionsOrCleanup() throws Exception {
        String alice = token("alice");
        String first = session(alice);
        mvc.perform(as(get(first + "/history"), alice)).andExpect(status().isOk());
        String second = session(alice);
        var response =
                mvc.perform(as(get(second + "/history?after=1"), alice))
                        .andExpect(status().isTooManyRequests())
                        .andExpect(jsonPath("$.code").value("RATE_LIMITED"))
                        .andExpect(jsonPath("$.details.requestGroup").value("HISTORY"))
                        .andReturn()
                        .getResponse();
        int seconds = JsonPath.read(response.getContentAsString(), "$.details.retryAfterSeconds");
        assertThat(seconds).isBetween(1, 60);
        assertThat(response.getHeader("Retry-After")).isEqualTo(String.valueOf(seconds));
        String sam = token("sam");
        mvc.perform(as(get(session(sam) + "/history"), sam)).andExpect(status().isOk());
        mvc.perform(as(get("/api/v1/models/options"), alice)).andExpect(status().isOk());
        mvc.perform(as(get("/api/v1/analysis/fields"), alice))
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.details.requestGroup").value("WORKSPACE"));
        String question = q("{'text':'上周GMV','modelId':'rules'}");
        mvc.perform(json(post(first + "/messages"), alice, question))
                .andExpect(status().isAccepted());
        mvc.perform(json(post(second + "/messages"), alice, question))
                .andExpect(status().isTooManyRequests())
                .andExpect(header().exists("X-Operation-Id"))
                .andExpect(jsonPath("$.details.requestGroup").value("QUESTION"));
        mvc.perform(json(post(first + "/business-actions"), alice, "{}"))
                .andExpect(status().isTooManyRequests())
                .andExpect(header().exists("X-Operation-Id"))
                .andExpect(jsonPath("$.details.requestGroup").value("QUESTION"));
        mvc.perform(as(delete(second), alice)).andExpect(status().isNoContent());
    }

    @Test
    void eventStreamRefusalIsJsonEvenWhenOnlyEventsAreAccepted() throws Exception {
        String user = token("ada");
        String path = session(user) + "/events";
        mvc.perform(as(get(path), user).accept(MediaType.TEXT_EVENT_STREAM))
                .andExpect(status().isOk());
        mvc.perform(as(get(path), user).accept(MediaType.TEXT_EVENT_STREAM))
                .andExpect(status().isTooManyRequests())
                .andExpect(header().exists("Retry-After"))
                .andExpect(jsonPath("$.details.requestGroup").value("STREAM"));
    }
}
