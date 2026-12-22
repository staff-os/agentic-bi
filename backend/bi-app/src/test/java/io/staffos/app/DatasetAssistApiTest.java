package io.staffos.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import com.sun.net.httpserver.HttpServer;
import io.staffos.app.config.ModelCatalog;
import io.staffos.modeling.DatasetReviews;
import io.staffos.modeling.DatasetSpec;
import io.staffos.modeling.DatasetSpec.ValueSpec;
import io.staffos.semantic.service.SemanticRepository;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Modeling hints over HTTP: who may use them, what they store and what the model is told. */
class DatasetAssistApiTest extends ApiTestSupport {
  private static final String BASE = "/api/v1/datasets";
  private static final String SQL =
      "SELECT dt, region_code AS prov, channel AS way, page_view FROM fct_traffic_di";
  @Autowired JsonMapper mapper;
  @Autowired JdbcClient jdbc;
  @Autowired DatasetReviews reviews;
  @Autowired SemanticRepository semantics;

  private DatasetSpec create(String key, String token) throws Exception {
    String view =
        body(
            json(
                post(BASE),
                token,
                mapper.writeValueAsString(
                    Map.of(
                        "key",
                        key,
                        "name",
                        "辅助" + key,
                        "domain",
                        "trade",
                        "dataSource",
                        "warehouse",
                        "sql",
                        SQL))));
    return mapper.treeToValue(mapper.readTree(view).path("draft"), DatasetSpec.class);
  }

  @Test
  void joinsAndSimilarTablesAreForStewards() throws Exception {
    String sam = token("sam");
    String alice = token("alice");
    DatasetSpec d = create("assist_join", sam);
    String draft = mapper.writeValueAsString(d);
    String joins = BASE + "/assist_join/joins/recommend";
    mvc.perform(json(post(joins), alice, draft)).andExpect(status().isForbidden());
    mvc.perform(json(post(joins), sam, draft))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.options.length()").value(1))
        .andExpect(jsonPath("$.options[0].baseColumn").value("prov"))
        .andExpect(jsonPath("$.options[0].table").value("dim_region"))
        .andExpect(jsonPath("$.options[0].lookupColumn").value("region_code"))
        .andExpect(jsonPath("$.options[0].matchRate").value(1.0));
    mvc.perform(json(post(joins + "?table=nowhere"), sam, draft)).andExpect(status().isNotFound());
    String schema =
        JsonPath.<List<String>>read(
                body(as(get("/api/v1/datasources/warehouse/tables"), sam)),
                "$[?(@.name=='fct_traffic_di')].schema")
            .getFirst();
    var similar =
        get(BASE + "/similar-tables")
            .param("dataSource", "warehouse")
            .param("schema", schema)
            .param("table", "fct_traffic_di");
    mvc.perform(as(similar, sam))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.total").value(0));
    mvc.perform(
            as(
                get(BASE + "/similar-tables")
                    .param("dataSource", "warehouse")
                    .param("schema", schema)
                    .param("table", "fct_traffic_di"),
                alice))
        .andExpect(status().isForbidden());
    mvc.perform(as(delete(BASE + "/assist_join"), sam)).andExpect(status().isNoContent());
  }

  @Test
  void newValuesAreFlaggedIgnoredAndForgottenWithTheDataset() throws Exception {
    String sam = token("sam");
    DatasetSpec d = create("assist_review", sam);
    String dim = d.field("way").orElseThrow().dimension();
    DatasetSpec known =
        d.mapDimension(
            dim,
            x ->
                x.withValues(
                    List.of(new ValueSpec("搜索", List.of()), new ValueSpec("推荐", List.of()))));
    body(json(put(BASE + "/assist_review?version=0"), sam, mapper.writeValueAsString(known)));
    String at = BASE + "/assist_review/review";
    mvc.perform(as(post(at + "/check"), sam)).andExpect(status().isNotFound());
    mvc.perform(as(post(BASE + "/assist_review/publish?version=1"), sam))
        .andExpect(status().isOk());

    reviews.tick();
    String open = body(as(get(at), sam));
    List<String> found = JsonPath.read(open, "$.findings[*].now");
    assertThat(found).containsExactlyInAnyOrder("直播", "线下");
    assertThat(JsonPath.<String>read(open, "$.checkedAt")).isNotBlank();
    mvc.perform(as(get(BASE + "/pending-reviews"), sam))
        .andExpect(jsonPath("$.assist_review").value(2));
    mvc.perform(as(get(at), token("alice"))).andExpect(status().isForbidden());
    // 通知只写数量，不写取值。
    String notice =
        jdbc.sql("SELECT body FROM inbox_message WHERE title LIKE ?")
            .param("%辅助assist_review%需要复核")
            .query(String.class)
            .single();
    assertThat(notice).contains("2 个未登记的取值").doesNotContain("直播", "线下");

    String id = JsonPath.read(open, "$.findings[0].id");
    mvc.perform(
            json(
                post(at + "/ignore"),
                sam,
                mapper.writeValueAsString(Map.of("findings", List.of(id)))))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.findings.length()").value(1));
    mvc.perform(as(post(at + "/check"), sam))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.findings.length()").value(1));
    mvc.perform(json(post(at + "/ignore"), sam, "{}")).andExpect(status().isBadRequest());

    mvc.perform(as(delete(BASE + "/assist_review"), sam)).andExpect(status().isNoContent());
    assertThat(
            jdbc.sql("SELECT COUNT(*) FROM dataset_review WHERE dataset = 'assist_review'")
                .query(Integer.class)
                .single())
        .isZero();
  }

  @Test
  void draftedSynonymsAreCheckedAndOnlyNamesAreSent() throws Exception {
    String sam = token("sam");
    String ada = token("ada");
    DatasetSpec d = create("assist_text", sam);
    String url = BASE + "/assist_text/descriptions/draft";
    String draft = mapper.writeValueAsString(d);
    mvc.perform(json(post(url), token("alice"), draft)).andExpect(status().isForbidden());
    mvc.perform(json(post(url), sam, draft))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("分析模型")));

    var asked = new AtomicReference<JsonNode>();
    var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    server.createContext(
        "/v1/chat/completions",
        x -> {
          try (x) {
            asked.set(mapper.readTree(x.getRequestBody()));
            String text =
                q("{'fields':[{'key':'way','description':'访客来源','synonyms':['引流方式','GMV','本周']}]}");
            byte[] reply =
                mapper
                    .writeValueAsString(
                        Map.of(
                            "choices", List.of(Map.of("message", Map.of("content", text))),
                            "usage", Map.of("total_tokens", 9)))
                    .getBytes(StandardCharsets.UTF_8);
            x.sendResponseHeaders(200, reply.length);
            x.getResponseBody().write(reply);
          }
        });
    server.start();
    long revision =
        ((Number) JsonPath.read(body(as(get("/api/v1/models"), ada)), "$.revision")).longValue();
    String model =
        mapper.writeValueAsString(
            new ModelCatalog.ModelDraft(
                "描述模型",
                "Custom",
                "http://127.0.0.1:" + server.getAddress().getPort() + "/v1",
                "local",
                5,
                true,
                "",
                false));
    String saved = body(json(post("/api/v1/models?revision=" + revision), ada, model));
    String id = JsonPath.<List<String>>read(saved, "$.models[?(@.name=='描述模型')].id").getFirst();
    try {
      mvc.perform(
              json(
                  put("/api/v1/models/routing?revision=" + (revision + 1)),
                  ada,
                  mapper.writeValueAsString(new ModelCatalog.ModelRouting("rules", id, "rules"))))
          .andExpect(status().isOk());
      long version = semantics.current().version();
      String result = body(json(post(url), sam, draft));
      assertThat(JsonPath.<String>read(result, "$.drafts[0].description")).isEqualTo("访客来源");
      List<List<String>> blockers = JsonPath.read(result, "$.drafts[0].synonyms[*].blockers");
      assertThat(blockers.get(0)).isEmpty();
      assertThat(blockers.get(1)).singleElement().asString().contains("已经用于");
      assertThat(blockers.get(2)).singleElement().asString().contains("时间");
      String sent = asked.get().path("messages").toString();
      assertThat(sent).contains("way").doesNotContain("直播", "warehouse", "sam");
      assertThat(semantics.current().version()).isEqualTo(version);
      mvc.perform(as(get(BASE + "/assist_text"), sam)).andExpect(jsonPath("$.version").value(0));
    } finally {
      server.stop(0);
      // 配置记录带版本号，整条删除，后面的测试才能从空配置开始。
      String tenant = JsonPath.read(body(as(get("/api/v1/auth/me"), ada)), "$.tenant");
      jdbc.sql("DELETE FROM llm_usage WHERE tenant=?").param(tenant).update();
      jdbc.sql("DELETE FROM llm_catalog WHERE tenant=?").param(tenant).update();
      mvc.perform(as(delete(BASE + "/assist_text"), sam)).andExpect(status().isNoContent());
    }
  }
}
