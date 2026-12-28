package io.staffos.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import io.staffos.app.store.SharedSemantics;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.TestPropertySource;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/** 两份文件都有「押金金额」。没有指定数据集时，按租户的模式选用、反问或只统计。 */
@TestPropertySource(
        properties =
                "spring.datasource.url=jdbc:h2:mem:datasetChoice;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH")
class DatasetChoiceApiTest extends IsolatedApiTestSupport {
    private static final String MODE = "/api/v1/semantic/dataset-choice";

    @Autowired JsonMapper mapper;
    @Autowired SharedSemantics semantics;
    @Autowired JdbcClient db;

    @BeforeEach
    void publish() throws Exception {
        db.sql("DELETE FROM dataset_choice_mode").update();
        db.sql("DELETE FROM dataset_choice_decision").update();
        if (semantics.current().dataset("rent_a_model").isEmpty()) {
            file("rent_a", "柜台租赁", "柜台租赁·押金金额", "日期,柜台,押金\n2026-12-08,一号柜,30\n2026-12-10,二号柜,12\n");
            file("rent_b", "线上租赁", "线上租赁·押金金额", "日期,小程序,押金\n2026-12-09,借一借,500\n");
        }
    }

    private void file(String key, String name, String metric, String csv) throws Exception {
        String sam = token("sam");
        mvc.perform(
                        multipart("/api/v1/datasources/upload")
                                .file(
                                        new MockMultipartFile(
                                                "file",
                                                "data.csv",
                                                "text/csv",
                                                csv.getBytes(StandardCharsets.UTF_8)))
                                .param("key", key)
                                .param("name", name)
                                .header("Authorization", "Bearer " + sam))
                .andExpect(status().isCreated());
        String path = "/api/v1/datasets/" + key + "_model";
        String view =
                body(
                        json(
                                post("/api/v1/datasets"),
                                sam,
                                mapper.writeValueAsString(
                                        Map.of(
                                                "key",
                                                key + "_model",
                                                "name",
                                                name,
                                                "domain",
                                                "trade",
                                                "dataSource",
                                                key,
                                                "table",
                                                "uploaded_data"))));
        var draft = (ObjectNode) mapper.readTree(view).get("draft").deepCopy();
        draft.putArray("metrics")
                .add(
                        mapper.readTree(
                                q(
                                        "{'key':'"
                                                + key
                                                + "_deposit','name':'"
                                                + metric
                                                + "','synonyms':['押金金额'],'description':'','aggregation':{'function':'SUM','field':'field_3'},"
                                                + "'filters':[],'additivity':'ADDITIVE','unit':'元','format':'number','polarity':'HIGHER_BETTER'}")));
        mvc.perform(json(put(path + "?version=0"), sam, mapper.writeValueAsString(draft)))
                .andExpect(status().isOk());
        mvc.perform(as(post(path + "/publish?version=1"), sam)).andExpect(status().isOk());
    }

    private void mode(String mode, long revision) throws Exception {
        mvc.perform(
                        json(
                                put(MODE),
                                token("ada"),
                                q("{'mode':'" + mode + "','revision':" + revision + "}")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.mode").value(mode));
    }

    private String session(String token) throws Exception {
        return JsonPath.read(
                body(json(post("/api/v1/sessions"), token, q("{'title':'押金'}"))), "$.id");
    }

    private Map<String, Object> ask(String sid, String token, String text, String choice)
            throws Exception {
        return asks(sid, token, text, choice, "");
    }

    /** 用户用 @ 限定一份数据提问。 */
    private Map<String, Object> pinned(String sid, String token, String text, String dataset)
            throws Exception {
        return asks(sid, token, text, "", ",'datasets':['" + dataset + "']");
    }

    private Map<String, Object> asks(
            String sid, String token, String text, String choice, String limit) throws Exception {
        int turns = replies(sid, token).size();
        String extra =
                choice.isEmpty()
                        ? limit
                        : ",'choice':{'kind':'dataset','text':'"
                                + text
                                + "','value':'"
                                + choice
                                + "','label':'数据'}";
        mvc.perform(
                        json(
                                post("/api/v1/sessions/" + sid + "/messages"),
                                token,
                                q("{'text':'" + text + "'" + extra + "}")))
                .andExpect(status().isAccepted());
        long until = System.nanoTime() + Duration.ofSeconds(20).toNanos();
        while (replies(sid, token).size() <= turns && System.nanoTime() < until) {
            Thread.sleep(50);
        }
        return replies(sid, token).getLast();
    }

    private List<Map<String, Object>> replies(String sid, String token) throws Exception {
        return list(body(as(get("/api/v1/sessions/" + sid + "/history"), token)), "$[*]").stream()
                .filter(e ->
                        List.of("answer", "clarification", "out_of_scope", "error")
                                .contains(e.get("type")))
                .toList();
    }

    @Test
    void anActiveTenantPicksTheOnlyDatasetThatFitsAndCanSwitch() throws Exception {
        mode("ACTIVE", 0);
        String sam = token("sam");
        String sid = session(sam);
        var picked = ask(sid, sam, "上周线上租赁的押金金额", "");
        assertThat(picked.get("type")).as(picked.toString()).isEqualTo("answer");
        assertThat(picked.toString()).contains("name=线上租赁", "500");
        // 已明确说出来源时，不能把无法按原句查询的另一份数据列作可切换项。
        assertThat(mapper.valueToTree(picked).path("payload").path("dataset").path("others").size())
                .isZero();
        var switched = ask(sid, sam, "上周押金金额", "rent_a_model");
        assertThat(switched.get("type")).isEqualTo("answer");
        assertThat(switched.toString()).contains("key=rent_a_model", "42");
        var counts = body(as(get(MODE), sam));
        assertThat(JsonPath.<Integer>read(counts, "$.counts[0].picked")).isEqualTo(1);
        assertThat(JsonPath.<Integer>read(counts, "$.counts[0].switched")).isEqualTo(1);
        mvc.perform(as(delete("/api/v1/sessions/" + sid), sam)).andExpect(status().isNoContent());
        assertThat(
                        db.sql("SELECT COUNT(*) FROM dataset_choice_decision")
                                .query(Long.class)
                                .single())
                .isZero();
    }

    @Test
    void severalDatasetsAreOfferedByName() throws Exception {
        mode("ACTIVE", 0);
        String sam = token("sam");
        String sid = session(sam);
        var asked = ask(sid, sam, "上周押金金额", "");
        assertThat(asked.get("type")).isEqualTo("clarification");
        assertThat(asked.toString())
                .contains("kind=dataset", "柜台租赁", "线上租赁", "rent_a_model", "rent_b_model");
        assertThat(ask(sid, sam, "上周押金金额", "rent_b_model").toString())
                .contains("key=rent_b_model", "500");
        assertThat(JsonPath.<Integer>read(body(as(get(MODE), sam)), "$.counts[0].switched"))
                .isZero();
    }

    @Test
    void observingChangesNoReply() throws Exception {
        String sam = token("sam");
        mode("OFF", 0);
        var before = ask(session(sam), sam, "上周押金金额", "");
        mode("SHADOW", 1);
        var after = ask(session(sam), sam, "上周押金金额", "");
        assertThat(after.get("payload")).isEqualTo(before.get("payload"));
        assertThat(body(as(get(MODE), sam))).contains("\"mode\":\"SHADOW\"", "\"asked\":1");
    }

    /** 澄清事件先于选表记录写入。按本次回复的序号等到判断落库，不能等到某个期望结论才停止。 */
    private void awaitDecision(String session, Map<String, Object> reply)
            throws InterruptedException {
        long until = System.nanoTime() + Duration.ofSeconds(20).toNanos();
        while (System.nanoTime() < until) {
            if (db.sql("SELECT seq FROM dataset_choice_decision WHERE session_id=? AND seq=?")
                    .params(session, reply.get("seq"))
                    .query(Long.class)
                    .optional()
                    .isPresent()) {
                return;
            }
            Thread.sleep(50);
        }
        throw new AssertionError("选表判断未在期限内写入");
    }

    private List<Boolean> agreed() {
        return db.sql(
                        "SELECT agreed FROM dataset_choice_decision WHERE agreed IS NOT NULL ORDER"
                                + " BY happened_at, seq")
                .query(Boolean.class)
                .list();
    }

    @Test
    void theUsersOwnChoiceSettlesWhetherTheShadowPickWasRight() throws Exception {
        mode("OFF", 0);
        mode("SHADOW", 1);
        String sam = token("sam");
        String question = "上周线上租赁的押金金额";
        String right = session(sam);
        var first = ask(right, sam, question, "");
        assertThat(first.get("type")).isEqualTo("clarification");
        awaitDecision(right, first);
        // 改问别的问题不算，同一个问题限定数据后才比较，不要求得到回答。
        pinned(right, sam, "本月押金金额", "rent_a_model");
        assertThat(agreed()).isEmpty();
        awaitDecision(right, pinned(right, sam, question + "？", "rent_b_model"));
        assertThat(agreed()).containsExactly(true);
        // 已经比较过的不重复计数。
        pinned(right, sam, question, "rent_a_model");
        assertThat(agreed()).containsExactly(true);

        String wrong = session(sam);
        awaitDecision(wrong, ask(wrong, sam, question, ""));
        awaitDecision(wrong, pinned(wrong, sam, question, "rent_a_model"));
        assertThat(agreed()).containsExactly(true, false);
        assertThat(body(as(get(MODE), sam))).contains("\"switched\":0");
    }

    @Test
    void anUnknownDatasetIsRefusedBeforeTheQuestionIsAsked() throws Exception {
        mode("ACTIVE", 0);
        String alice = token("alice");
        mvc.perform(
                        json(
                                post("/api/v1/sessions/" + session(alice) + "/messages"),
                                alice,
                                q(
                                        "{'text':'上周押金金额','choice':{'kind':'dataset','text':'上周押金金额',"
                                            + "'value':'no_such_model','label':'x'}}")))
                .andExpect(status().is4xxClientError());
    }

    @Test
    void onlyAdministratorsSwitchAndStaleRevisionsConflict() throws Exception {
        mvc.perform(json(put(MODE), token("sam"), q("{'mode':'ACTIVE','revision':0}")))
                .andExpect(status().isForbidden());
        assertThat(body(as(get(MODE), token("sam")))).contains("\"canManage\":false", "SHADOW");
        mode("ACTIVE", 0);
        mvc.perform(json(put(MODE), token("ada"), q("{'mode':'OFF','revision':0}")))
                .andExpect(status().isConflict());
        mode("SHADOW", 1);
    }
}
