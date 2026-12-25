package io.staffos.app;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/** Boots the whole application on H2 with the demo warehouse, in the dev and test profiles. */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles({"dev", "test"})
abstract class ApiTestSupport {
    @Autowired MockMvc mvc;

    String token(String user) throws Exception {
        String body =
                mvc.perform(post("/api/v1/dev/token/" + user))
                        .andExpect(status().isOk())
                        .andReturn()
                        .getResponse()
                        .getContentAsString();
        return JsonPath.read(body, "$.token");
    }

    String body(MockHttpServletRequestBuilder b) throws Exception {
        return mvc.perform(b).andReturn().getResponse().getContentAsString();
    }

    static MockHttpServletRequestBuilder as(MockHttpServletRequestBuilder b, String token) {
        return b.header("Authorization", "Bearer " + token);
    }

    static MockHttpServletRequestBuilder json(
            MockHttpServletRequestBuilder b, String token, String body) {
        return as(b, token).contentType(MediaType.APPLICATION_JSON).content(body);
    }

    /** Single quotes to double quotes, for readable JSON in tests. */
    static String q(String singleQuoted) {
        return singleQuoted.replace('\'', '"');
    }

    static List<Map<String, Object>> list(String body, String path) {
        return JsonPath.read(body, path);
    }
}
