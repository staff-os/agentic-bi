package io.staffos.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.RequestBuilder;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.MockMultipartHttpServletRequestBuilder;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@TestPropertySource(
        properties = {
            "spring.datasource.url=jdbc:h2:mem:goal_api;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH;DB_CLOSE_DELAY=-1",
            "bi.goals.enabled=true",
            "bi.goals.progress-enabled=true",
            "BI_NEO4J_URL=",
            "BI_PGVECTOR_ENABLED=false"
        })
class GoalApiTest extends IsolatedApiTestSupport {
    private static final String ROOT = "/api/v1/goals";
    private static final String PLANS = ROOT + "/plans";
    private static final String KEY = "Idempotency-Key";
    private final JsonMapper mapper = JsonMapper.builder().build();

    private static MockMultipartHttpServletRequestBuilder as(
            MockMultipartHttpServletRequestBuilder b, String token) {
        return b.header("Authorization", "Bearer " + token);
    }

    private JsonNode request(RequestBuilder b, int expected) throws Exception {
        var content =
                mvc.perform(b)
                        .andExpect(status().is(expected))
                        .andReturn()
                        .getResponse()
                        .getContentAsByteArray();
        return mapper.readTree(content);
    }

    private static MockHttpServletRequestBuilder write(String path, String token, String body) {
        return json(post(path), token, q(body)).header(KEY, UUID.randomUUID().toString());
    }

    private static MockMultipartFile csv(String amount) {
        return new MockMultipartFile(
                "lines",
                "goals.csv",
                "text/csv",
                ("orgCode,parentCode,amount\n华东,," + amount + "\n")
                        .getBytes(StandardCharsets.UTF_8));
    }

    private long grant(String path, String admin, long lock, boolean reader) throws Exception {
        var grants =
                """
                {"expectedRev":%d,"grants":[
                {"principalType":"USER","principalId":"ada","orgId":"*","permission":"MANAGE"},
                {"principalType":"USER","principalId":"sam","orgId":"*","permission":"MANAGE"}%s]}
                """
                        .formatted(
                                lock,
                                reader
                                        ? ",{\"principalType\":\"USER\",\"principalId\":\"alice\",\"orgId\":\"华东\",\"permission\":\"READ\"}"
                                        : "");
        return request(
                        json(put(path + "/grants"), admin, grants)
                                .header(KEY, UUID.randomUUID().toString()),
                        200)
                .path("lockRev")
                .asLong();
    }

    private void publish(String path, String author, String admin, long rev, long head)
            throws Exception {
        String url = path + "/revisions/" + rev + "/";
        String op = "{'expectedRev':%d,'expectedHead':%d}";
        request(write(url + "submit", author, op.formatted(1, head)), 200);
        request(write(url + "approve", author, op.formatted(2, head)), 403);
        request(write(url + "approve", admin, op.formatted(1, head)), 409);
        request(write(url + "approve", admin, op.formatted(2, head)), 200);
        var result = request(write(url + "publish", admin, op.formatted(3, head)), 200);
        assertThat(result.path("state").asString()).isEqualTo("PUBLISHED");
    }

    private long draft(String path, String author, long lock, long head, String amount)
            throws Exception {
        var preview =
                request(as(multipart(path + "/imports/preview").file(csv(amount)), author), 200);
        assertThat(preview.path("valid").asBoolean()).isTrue();
        String payload =
                q(
                        "{'expectedRev':%d,'expectedHead':%d,'previewId':'%s','sourceBatch':'finance-v1','reason':'月度计划'}"
                                .formatted(lock, head, preview.path("previewId").asString()));
        var data =
                new MockMultipartFile(
                        "request",
                        "draft.json",
                        "application/json",
                        payload.getBytes(StandardCharsets.UTF_8));
        String id = UUID.randomUUID().toString();
        var url = path + "/revisions";
        request(as(multipart(url).file(csv("99.99")).file(data), author).header(KEY, id), 409);
        var created =
                request(
                        as(multipart(url).file(csv(amount)).file(data), author).header(KEY, id),
                        201);
        var repeated =
                request(
                        as(multipart(url).file(csv(amount)).file(data), author).header(KEY, id),
                        201);
        assertThat(repeated).isEqualTo(created);
        return created.path("revision").asLong();
    }

    @Test
    void comparePublishedPlansAndRecheckScope() throws Exception {
        var admin = token("ada");
        var author = token("sam");
        var east = token("alice");
        String input = "{'month':'2026-11','metricKey':'gmv','orgDimension':'area'}";
        request(write(PLANS, author, input), 403);
        var plan = request(write(PLANS, admin, input), 201);
        String id = plan.path("planId").asString();
        var path = PLANS + "/" + id;
        long lock = grant(path, admin, 1, true);
        var bad = request(as(multipart(path + "/imports/preview").file(csv("1.005")), author), 200);
        assertThat(bad.path("valid").asBoolean()).isFalse();
        var rev = draft(path, author, lock, 0, "1000000");
        publish(path, author, admin, rev, 0);
        var current = request(as(get(PLANS), admin), 200).get(0);
        var revision = draft(path, author, current.path("lockRev").asLong(), 1, "1200000");
        publish(path, author, admin, revision, 1);
        var query =
                q(
                        "{'planId':'"
                                + id
                                + "','orgId':'华东','selectors':[{'type':'ORIGINAL'},{'type':'CURRENT'}]}");
        var r = request(json(post(ROOT + "/progress"), east, query), 200);
        assertThat(r.path("throughDate").asString()).isEqualTo("2026-11-30");
        var first = r.path("rows").get(0);
        var next = r.path("rows").get(1);
        assertThat(first.path("target").asString()).isEqualTo("1000000.00");
        assertThat(next.path("target").asString()).isEqualTo("1200000.00");
        assertThat(next.path("actual").asString()).isEqualTo(first.path("actual").asString());
        assertThat(next.path("automaticAllowed").asBoolean()).isFalse();
        assertThat(
                        new BigDecimal(first.path("variance").asString())
                                .subtract(new BigDecimal(next.path("variance").asString())))
                .isEqualByComparingTo("200000");
        request(json(post(ROOT + "/progress"), east, query.replace("华东", "华南")), 404);
        request(json(post(ROOT + "/progress"), east, query.replace("CURRENT", "ORIGINAL")), 400);
        request(json(post(ROOT + "/progress"), east, query.replace("ORIGINAL", "AS_OF")), 400);
        request(as(get(path + "/revisions/1"), east), 404);
        var link =
                request(json(post(ROOT + "/references"), east, query), 200)
                        .path("goalRef")
                        .asString();
        assertThat(link).startsWith("gpr_");
        var ref = ROOT + "/references/" + link + "/progress";
        var result = request(json(post(ref), east, "{}"), 200);
        assertThat(result.path("result").path("rows")).isEqualTo(r.path("rows"));
        request(json(post(ref), token("bob"), "{}"), 404);
        checkAssurance(id, east, admin, revision);
        var before = request(as(get(PLANS), admin), 200).get(0);
        grant(path, admin, before.path("lockRev").asLong(), false);
        request(json(post(ref), east, "{}"), 404);
        mvc.perform(json(post(ROOT + "/progress"), east, query))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.rows").doesNotExist());
    }

    private void checkAssurance(String id, String reader, String admin, long revision)
            throws Exception {
        String proof =
                q(
                        "{'planId':'"
                                + id
                                + "','revision':"
                                + revision
                                + ",'orgId':'华东','throughDate':'2026-11-30','dataThrough':'2026-11-29','attestation':'batch-42'}");
        String path = ROOT + "/references/assurance";
        request(json(post(path), reader, proof), 404);
        request(json(post(path), admin, proof.replace("batch-42", "!")), 400);
        request(json(post(path), admin, proof), 200);
        request(json(post(path), admin, proof), 409);
        var params = q("{'planId':'" + id + "','orgId':'华东','selectors':[{'type':'CURRENT'}]}");
        var actual = request(json(post(ROOT + "/progress"), reader, params), 200);
        assertThat(actual.path("dataThrough").asString()).isEqualTo("2026-11-29");
        assertThat(actual.path("rows").get(0).path("state").asString()).isEqualTo("HOLD");
        assertThat(actual.path("rows").get(0).path("variance").isNull()).isTrue();
    }
}
