package io.staffos.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;
import tools.jackson.databind.json.JsonMapper;

/**
 * Two users with the same permissions share cached results, and both can download what they see.
 */
class SharedResultsApiTest extends ApiTestSupport {
    @Autowired JsonMapper mapper;

    @Value("${bi.security.jwt-secret}")
    String secret;

    /** An analyst token beside the demo users. */
    private String analyst(String tenant, String user, String area) {
        var key = new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256");
        Instant now = Instant.now();
        var claims =
                JwtClaimsSet.builder()
                        .subject(user)
                        .issuedAt(now)
                        .expiresAt(now.plus(Duration.ofHours(1)))
                        .claim("tenant", tenant)
                        .claim("workspace", "w1")
                        .claim("roles", List.of("analyst"))
                        .claim("attrs", Map.of("area", List.of(area)))
                        .claim("clearance", 1)
                        .build();
        return NimbusJwtEncoder.withSecretKey(key)
                .build()
                .encode(
                        JwtEncoderParameters.from(
                                JwsHeader.with(MacAlgorithm.HS256).build(), claims))
                .getTokenValue();
    }

    private String csv(String token, String id) throws Exception {
        return mvc.perform(as(get("/api/v1/results/" + id + "/csv"), token))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString();
    }

    private void refused(String token, String id) throws Exception {
        mvc.perform(as(get("/api/v1/results/" + id + "/csv"), token))
                .andExpect(status().isForbidden());
    }

    /** A published dashboard shared in the tenant with one table; returns the widget's data path. */
    private String widget(String owner) throws Exception {
        String created = body(json(post("/api/v1/dashboards"), owner, q("{'title':'共享导出'}")));
        String path = "/api/v1/dashboards/" + JsonPath.<String>read(created, "$.id");
        String made =
                body(
                        json(
                                post("/api/v1/dashboards/widgets/from-question"),
                                owner,
                                q("{'question':'上周各省份的GMV'}")));
        Object widget = JsonPath.read(made, "$.widget");
        body(json(post(path + "/widgets"), owner, mapper.writeValueAsString(widget)));
        String view = body(json(put(path + "/visibility"), owner, q("{'visibility':'TENANT'}")));
        int version = JsonPath.read(view, "$.version");
        String published = body(as(post(path + "/publish?version=" + version), owner));
        return path
                + "/widgets/"
                + JsonPath.<String>read(published, "$.published.widgets[0].id")
                + "/data";
    }

    @Test
    void bothViewersOfAWidgetExportIt() throws Exception {
        String first = analyst("t1", "share-first", "华东");
        String second = analyst("t1", "share-second", "华东");
        String south = analyst("t1", "share-south", "华南");
        String data = widget(first);

        String seen = body(json(post(data), first, "{}"));
        String again = body(json(post(data), second, "{}"));
        String firstId = JsonPath.read(seen, "$.result.resultId");
        String secondId = JsonPath.read(again, "$.result.resultId");
        assertThat((Boolean) JsonPath.read(again, "$.result.cached")).isTrue();
        assertThat(csv(second, secondId)).isEqualTo(csv(first, firstId)).contains("浙江");
        refused(second, firstId);
        refused(first, secondId);

        String other = body(json(post(data), south, "{}"));
        String southId = JsonPath.read(other, "$.result.resultId");
        assertThat((Boolean) JsonPath.read(other, "$.result.cached")).isFalse();
        assertThat(csv(south, southId)).contains("广东").doesNotContain("浙江");
        refused(south, firstId);
        refused(south, secondId);
    }

    @Test
    void anotherTenantNeverSharesResults() throws Exception {
        String query =
                q(
                        "{'version':'semq/v1','metrics':['gmv'],'dimensions':['province'],'limit':37,"
                            + "'time':{'range':{'relative':'last_week'}}}");
        String first = analyst("t1", "tenant-first", "华东");
        String second = analyst("t1", "tenant-second", "华东");
        // The same user name and permissions, in another tenant.
        String outside = analyst("t2", "tenant-first", "华东");

        String firstId =
                JsonPath.read(body(json(post("/api/v1/query"), first, query)), "$.resultId");
        String shared = body(json(post("/api/v1/query"), second, query));
        assertThat((Boolean) JsonPath.read(shared, "$.cached")).isTrue();
        String secondId = JsonPath.read(shared, "$.resultId");
        assertThat(csv(second, secondId)).isEqualTo(csv(first, firstId));

        String separate = body(json(post("/api/v1/query"), outside, query));
        assertThat((Boolean) JsonPath.read(separate, "$.cached")).isFalse();
        csv(outside, JsonPath.read(separate, "$.resultId"));
        refused(outside, firstId);
        refused(outside, secondId);
        refused(first, JsonPath.read(separate, "$.resultId"));
    }

    @Test
    void bothAskersDownloadTheSameAnswer() throws Exception {
        String first = analyst("t1", "ask-first", "华东");
        String second = analyst("t1", "ask-second", "华东");
        String firstId = JsonPath.read(ask(first), "$.resultId");
        Map<String, Object> cached = ask(second);
        assertThat(cached).containsEntry("cached", true);
        String secondId = (String) cached.get("resultId");
        assertThat(csv(second, secondId)).isEqualTo(csv(first, firstId)).startsWith("province,");
        refused(second, firstId);
    }

    /** Asks in a new conversation and returns the answer's query result. */
    private Map<String, Object> ask(String token) throws Exception {
        String sid =
                JsonPath.read(
                        body(json(post("/api/v1/sessions"), token, q("{'title':'下载'}"))), "$.id");
        mvc.perform(
                        json(
                                post("/api/v1/sessions/" + sid + "/messages"),
                                token,
                                q("{'text':'上周各省份的订单数'}")))
                .andExpect(status().isAccepted());
        long deadline = System.nanoTime() + Duration.ofSeconds(60).toNanos();
        while (System.nanoTime() < deadline) {
            String history = body(as(get("/api/v1/sessions/" + sid + "/history"), token));
            List<Map<String, Object>> results =
                    list(history, "$[?(@.type == 'answer')].payload.result");
            if (!results.isEmpty()) {
                return results.get(0);
            }
            Thread.sleep(50);
        }
        throw new AssertionError("No answer");
    }
}
