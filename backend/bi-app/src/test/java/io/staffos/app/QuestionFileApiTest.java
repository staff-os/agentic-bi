package io.staffos.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import io.staffos.app.store.QuestionFiles;
import io.staffos.common.BiException;
import io.staffos.common.Scope;
import io.staffos.semantic.service.SemanticRepository;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.request.MockMultipartHttpServletRequestBuilder;

class QuestionFileApiTest extends ApiTestSupport {
    private static final String URL = "/api/v1/question-files";
    private static final String SESSIONS = "/api/v1/sessions";

    private static MockMultipartHttpServletRequestBuilder as(
            MockMultipartHttpServletRequestBuilder request, String token) {
        return request.header("Authorization", "Bearer " + token);
    }

    private String body(MockMultipartHttpServletRequestBuilder request) throws Exception {
        return mvc.perform(request)
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString();
    }

    private static MockMultipartFile file(String name, String contents) {
        return new MockMultipartFile(
                "file",
                name,
                "application/octet-stream",
                contents.getBytes(StandardCharsets.UTF_8));
    }

    private String session(String token) throws Exception {
        return JsonPath.read(body(json(post(SESSIONS), token, "{}")), "$.id");
    }

    private static String message(String key, String question) {
        return q("{'text':'" + question + "','datasets':['" + key + "']}");
    }

    private Map<?, ?> ask(String token, String sid, String key, String question, int turns)
            throws Exception {
        mvc.perform(json(post(SESSIONS + "/" + sid + "/messages"), token, message(key, question)))
                .andExpect(status().isAccepted());
        long deadline = System.nanoTime() + Duration.ofSeconds(30).toNanos();
        do {
            String history = body(as(get(SESSIONS + "/" + sid + "/history"), token));
            List<Map<String, Object>> events = list(history, "$");
            if (events.stream().filter(e -> "turn_done".equals(e.get("type"))).count() >= turns) {
                var event = events.get(events.size() - 2);
                assertThat(event.get("type")).as(history).isEqualTo("answer");
                return (Map<?, ?>) event.get("payload");
            }
            Thread.sleep(60);
        } while (System.nanoTime() < deadline);
        throw new AssertionError("等待文件问数超时");
    }

    @Test
    void oldAndUndatedRowsCountAndSumOnlyForOwner(
            @Autowired SemanticRepository semantics, @Autowired JdbcClient jdbc) throws Exception {
        var alice = token("alice");
        var admin = token("ada");
        var csv =
                file(
                        "统计.csv",
                        "日期,区域,运费,手机号\n2017-01-02,甲,30,13800000000\n,甲,12,\n2018-02-01,乙,,\n");
        var info = body(as(multipart(URL + "/inspect").file(csv), alice));
        assertThat(info)
                .contains("运费", "区域", "日期")
                .doesNotContain("手机号", "13800000000", "2017-01-02");
        for (String invalid :
                List.of("field_4:SUM", "field_2:AVG", "field_3:COUNT", "field_3:sql")) {
            mvc.perform(as(multipart(URL).file(csv).param("measures", invalid), alice))
                    .andExpect(status().isBadRequest());
        }
        var result =
                mvc.perform(
                                as(
                                        multipart(URL)
                                                .file(csv)
                                                .param("measures", "field_3:SUM")
                                                .param("timeField", "field_1"),
                                        alice))
                        .andExpect(status().isOk())
                        .andReturn()
                        .getResponse()
                        .getContentAsString();
        String key = JsonPath.read(result, "$.key");
        try {
            assertThat(semantics.current().dataset(key)).isEmpty();
            assertThat(body(as(get(URL), alice))).contains(key);
            assertThat(body(as(get(URL), admin))).doesNotContain(key);
            assertThat(
                            jdbc.sql("SELECT payload FROM question_file WHERE file_key=?")
                                    .param(key)
                                    .query(String.class)
                                    .single())
                    .doesNotContain("手机号", "13800000000");
            mvc.perform(as(get(URL + "/" + key), admin)).andExpect(status().isNotFound());
            mvc.perform(as(delete(URL + "/" + key), admin)).andExpect(status().isNotFound());
            mvc.perform(
                            json(
                                    post(SESSIONS + "/" + session(admin) + "/messages"),
                                    admin,
                                    message(key, "运费是多少")))
                    .andExpect(status().isNotFound());
            var sid = session(alice);
            mvc.perform(
                            json(
                                    post(SESSIONS + "/" + sid + "/messages"),
                                    alice,
                                    q("{'text':'运费是多少','datasets':['" + key + "','sales']}")))
                    .andExpect(status().isBadRequest());
            var answer = ask(alice, sid, key, "运费是多少", 1);
            assertThat(answer.get("text").toString()).contains("42");
            assertThat(answer.toString()).doesNotContain("13800000000", "近30天", "近 30 天");
            var count = ask(alice, sid, key, "记录数是多少", 2);
            assertThat(count.get("text").toString()).contains("3");
        } finally {
            mvc.perform(as(delete(URL + "/" + key), alice)).andExpect(status().isNoContent());
        }
        mvc.perform(as(get(URL + "/" + key), alice)).andExpect(status().isNotFound());
        mvc.perform(
                        json(
                                post(SESSIONS + "/" + session(alice) + "/messages"),
                                alice,
                                message(key, "运费是多少")))
                .andExpect(status().isNotFound());
    }

    @Test
    void onlyClearAdditiveNumbersGetASumSuggestion() throws Exception {
        var alice = token("alice");
        String header =
                "销售额（元）,销量,毛利,流量,运费,金额,数量,件数,单价,毛利率,年龄,时点库存,余额,编码,序号,平均销量,日均销售额,金额（%）,温度,未知列,未知数,单件费用,订单编号,手机号";
        var numeric =
                String.join(",", java.util.Collections.nCopies(header.split(",").length, "12"));
        String inspected =
                body(
                        as(
                                multipart(URL + "/inspect")
                                        .file(file("业务.csv", header + "\n" + numeric)),
                                alice));
        assertThat(JsonPath.<List<String>>read(inspected, "$.suggestedSums"))
                .containsExactly(
                        "field_1", "field_2", "field_3", "field_4", "field_5", "field_6", "field_7",
                        "field_8");
        assertThat(inspected).doesNotContain("手机号");
    }

    @Test
    void adjustmentUsesRetainedFieldsAndLeavesOriginalQueryable(@Autowired QuestionFiles files)
            throws Exception {
        var alice = token("alice");
        var csv =
                file(
                        "一览 · 二月.csv",
                        "日期,区域,运费,手机号,成本,发货日期,销量\n"
                                + "2017-01-02,甲,30,13800000000,7,2017-01-03,9\n"
                                + "2017-01-03,乙,12,,2,2017-01-04,4");
        var original =
                body(
                        as(
                                multipart(URL)
                                        .file(csv)
                                        .param("measures", "field_7:SUM", "field_3:SUM")
                                        .param("timeField", "field_1"),
                                alice));
        String key = JsonPath.read(original, "$.key");
        String path = URL + "/" + key + "/adjust";
        assertThat(JsonPath.<String>read(original, "$.settings.sheet")).isEmpty();
        assertThat(JsonPath.<Integer>read(original, "$.settings.columns")).isEqualTo(7);
        assertThat(JsonPath.<Integer>read(original, "$.settings.excluded")).isEqualTo(1);
        assertThat(JsonPath.<List<String>>read(original, "$.settings.times[*].key"))
                .containsExactly("field_1");
        assertThat(JsonPath.<List<String>>read(original, "$.settings.measures[*].key"))
                .containsExactly("field_7", "field_3");
        assertThat(JsonPath.<List<String>>read(original, "$.settings.selections"))
                .containsExactly("field_7:SUM", "field_3:SUM");
        assertThat(JsonPath.<List<String>>read(original, "$.metrics"))
                .containsExactly("销量", "运费", "记录数");
        String same = q("{'timeField':'field_1','measures':['field_3:SUM','field_7:SUM']}");
        assertThat(JsonPath.<String>read(body(json(post(path), alice, same)), "$.key"))
                .isEqualTo(key);
        mvc.perform(json(post(path), token("ada"), same)).andExpect(status().isNotFound());
        for (var actor :
                List.of(
                        new Scope("t2", "w1", "alice", java.util.Set.of("admin"), Map.of(), 3),
                        new Scope(
                                "t1", "other", "alice", java.util.Set.of("admin"), Map.of(), 3))) {
            assertThatThrownBy(() -> files.adjust(actor, key, "", List.of()))
                    .isInstanceOf(BiException.class)
                    .hasMessageContaining("不可用");
        }
        for (var invalid :
                List.of(
                        "{'timeField':'field_6','measures':[]}",
                        "{'timeField':'','measures':['field_5:SUM']}",
                        "{'timeField':'','measures':['field_4:SUM']}",
                        "{'timeField':'','measures':['field_3:SUM','field_3:SUM']}",
                        "{'timeField':'','measures':[null]}",
                        "{}")) {
            mvc.perform(json(post(path), alice, q(invalid))).andExpect(status().isBadRequest());
        }
        var changed =
                body(json(post(path), alice, q("{'timeField':'','measures':['field_3:AVG']}")));
        String next = JsonPath.read(changed, "$.key");
        try {
            assertThat(next).isNotEqualTo(key);
            assertThat(JsonPath.<String>read(changed, "$.expiresAt"))
                    .isEqualTo(JsonPath.<String>read(original, "$.expiresAt"));
            assertThat(JsonPath.<List<String>>read(changed, "$.settings.selections"))
                    .containsExactly("field_3:AVG");
            assertThat(JsonPath.<List<?>>read(changed, "$.settings.times")).isEmpty();
            assertThat(JsonPath.<Integer>read(changed, "$.settings.excluded")).isEqualTo(1);
            mvc.perform(json(post(URL + "/" + next + "/adjust"), alice, same))
                    .andExpect(status().isBadRequest());
            assertThat(ask(alice, session(alice), key, "运费是多少", 1).get("text").toString())
                    .contains("42");
            assertThat(ask(alice, session(alice), next, "平均运费是多少", 1).get("text").toString())
                    .contains("21");
            assertThat(ask(alice, session(alice), key, "运费是多少", 1).get("text").toString())
                    .contains("42");
        } finally {
            mvc.perform(as(delete(URL + "/" + next), alice)).andExpect(status().isNoContent());
            mvc.perform(as(delete(URL + "/" + key), alice)).andExpect(status().isNoContent());
        }
        mvc.perform(json(post(path), alice, same)).andExpect(status().isNotFound());
    }

    @Test
    void tabSeparatedAndExpiry(@Autowired JdbcClient jdbc, @Autowired QuestionFiles files)
            throws Exception {
        var token = token("alice");
        var txt = file("明细.txt", "城市\t金额\n北京\t5\n南京\t9\n");
        mvc.perform(as(multipart(URL).file(txt).param("timeField", "field_1"), token))
                .andExpect(status().isBadRequest());
        mvc.perform(as(multipart(URL + "/inspect").file(file("note.txt", "标题\n普通文本")), token))
                .andExpect(status().isBadRequest());
        var reply =
                mvc.perform(as(multipart(URL).file(txt), token))
                        .andExpect(status().isOk())
                        .andReturn()
                        .getResponse()
                        .getContentAsString();
        String key = JsonPath.read(reply, "$.key");
        var sid = session(token);
        assertThat(ask(token, sid, key, "记录数是多少？", 1).get("text").toString()).contains("2");
        jdbc.sql("UPDATE question_file SET expires_at=CURRENT_TIMESTAMP WHERE file_key=?")
                .param(key)
                .update();
        mvc.perform(
                        json(
                                post(URL + "/" + key + "/adjust"),
                                token,
                                q("{'timeField':'','measures':[]}")))
                .andExpect(status().isNotFound());
        mvc.perform(as(get(URL + "/" + key), token)).andExpect(status().isNotFound());
        files.cleanup();
        assertThat(body(as(get(SESSIONS + "/" + sid + "/history"), token)))
                .contains("\"result\"")
                .doesNotContain("accessChanged");
        assertThat(
                        jdbc.sql("SELECT COUNT(*) FROM question_file WHERE file_key=?")
                                .param(key)
                                .query(Integer.class)
                                .single())
                .isZero();
    }
}
