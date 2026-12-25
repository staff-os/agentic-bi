package io.staffos.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import io.staffos.agent.Session;
import io.staffos.agent.SessionStore;
import io.staffos.agent.event.SessionEventStore;
import io.staffos.app.store.SessionSearch;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/** Searching one's own conversations by title and question. */
class SessionSearchApiTest extends ApiTestSupport {
    private static final Instant AT = Instant.parse("2026-12-10T00:00:00Z");
    @Autowired SessionStore sessions;
    @Autowired SessionEventStore events;

    /** A saved conversation of the demo tenant; the search tests only need what was asked. */
    private String saved(String owner, String title, int minute, String... questions)
            throws Exception {
        return saved(tenant(), owner, title, minute, questions);
    }

    private String saved(
            String tenant, String owner, String title, int minute, String... questions) {
        String id = "s_" + UUID.randomUUID().toString().replace("-", "").substring(0, 20);
        sessions.save(new Session(id, tenant, owner, title, AT.plusSeconds(60L * minute)));
        for (String q : questions) {
            events.append(
                    id,
                    "user_message",
                    Map.of(
                            "text",
                            q,
                            "datasets",
                            List.of(Map.of("key", "ds_x", "name", "限定数据名称"))));
            events.append(id, "answer", Map.of("text", "只在回答里出现的词"));
        }
        return id;
    }

    private String tenant() throws Exception {
        String made = body(json(post("/api/v1/sessions"), token("alice"), q("{'title':'租户'}")));
        mvc.perform(as(delete("/api/v1/sessions/" + JsonPath.read(made, "$.id")), token("alice")));
        return JsonPath.read(made, "$.tenant");
    }

    private String search(String user, String text) throws Exception {
        return body(as(get("/api/v1/sessions/search").param("q", text), token(user)));
    }

    private List<String> found(String user, String text) throws Exception {
        return JsonPath.read(search(user, text), "$[*].session.id");
    }

    @Test
    void titlesAndQuestionsAreFoundPinnedAndNewestFirst() throws Exception {
        String byTitle = saved("alice", "鲸鱼周报", 1);
        String byQuestion = saved("alice", "另一个标题", 2, "上周鲸鱼的GMV", "近8周鲸鱼趋势", "订单数");
        String pinned = saved("alice", "鲸鱼置顶", 0);
        mvc.perform(json(patch("/api/v1/sessions/" + pinned), token("alice"), q("{'pinned':true}")))
                .andExpect(status().isOk());

        String hits = search("alice", " 鲸鱼 ");
        assertThat(JsonPath.<List<String>>read(hits, "$[*].session.id"))
                .containsExactly(pinned, byQuestion, byTitle);
        assertThat(JsonPath.<String>read(hits, "$[1].question")).isEqualTo("近8周鲸鱼趋势");
        assertThat(JsonPath.<Map<String, Object>>read(hits, "$[2]").get("question")).isNull();
        assertThat(found("alice", "gmv")).contains(byQuestion);
    }

    @Test
    void otherPeopleAndOtherTenantsAreNeverFound() throws Exception {
        String mine = saved("alice", "机密水母计划", 1, "水母上周GMV");
        String elsewhere = saved("another-tenant", "alice", "水母他租户", 2, "水母他租户问句");
        assertThat(found("alice", "水母")).containsExactly(mine).doesNotContain(elsewhere);
        assertThat(search("bob", "水母")).isEqualTo("[]");
        assertThat(search("ada", "水母")).isEqualTo("[]");
        mvc.perform(get("/api/v1/sessions/search").param("q", "水母"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void wildcardsAndQuotesAreSearchedLiterally() throws Exception {
        String percent = saved("bob", "占比超过50%的海星", 1);
        saved("bob", "占比超过50的海星", 2);
        String underscore = saved("bob", "普通海星", 3, "海星_a 的指标!");
        saved("bob", "普通海星二", 4, "海星xa 的指标!");
        String quoted = saved("bob", "普通海星三", 5, "叫\"海星\\五\"的渠道");
        assertThat(found("bob", "50%的海星")).containsExactly(percent);
        assertThat(found("bob", "海星_a")).containsExactly(underscore);
        assertThat(found("bob", "指标!")).hasSize(2);
        assertThat(found("bob", "\"海星\\五\"")).containsExactly(quoted);
        assertThat(found("bob", "%%%")).isEmpty();
    }

    @Test
    void onlyWhatTheUserAskedCounts() throws Exception {
        String s = saved("sam", "海胆", 1, "海胆问句");
        assertThat(found("sam", "海胆")).containsExactly(s);
        assertThat(found("sam", "只在回答里出现的词")).isEmpty();
        assertThat(found("sam", "限定数据名称")).isEmpty();
        assertThat(found("sam", "datasets")).isEmpty();
    }

    @Test
    void resultsAreLimitedAndBadInputIsRefused() throws Exception {
        for (int i = 0; i < SessionSearch.MAX_HITS + 5; i++) {
            saved("sam", "珊瑚" + i, i, "珊瑚问句" + i);
        }
        List<String> titles = JsonPath.read(search("sam", "珊瑚"), "$[*].session.title");
        assertThat(titles).hasSize(SessionSearch.MAX_HITS).startsWith("珊瑚54").endsWith("珊瑚5");
        String sam = token("sam");
        for (String bad : List.of("", "  ", "长".repeat(SessionSearch.MAX_LENGTH + 1))) {
            mvc.perform(as(get("/api/v1/sessions/search").param("q", bad), sam))
                    .andExpect(status().isBadRequest());
        }
    }
}
