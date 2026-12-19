package io.staffos.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import io.staffos.modeling.DatasetSpec;
import io.staffos.modeling.DatasetSpec.AggSpec;
import io.staffos.modeling.DatasetSpec.FieldSpec;
import io.staffos.modeling.DatasetSpec.JoinSpec;
import io.staffos.modeling.DatasetSpec.KeyPair;
import io.staffos.modeling.DatasetSpec.MetricSpec;
import io.staffos.modeling.ModelingService.JoinSuggestion;
import io.staffos.semantic.model.Enums.Additivity;
import io.staffos.semantic.model.Enums.AggFunction;
import io.staffos.semantic.model.Enums.JoinType;
import io.staffos.semantic.model.Enums.Polarity;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import tools.jackson.databind.json.JsonMapper;

class DatasetApiTest extends ApiTestSupport {
  @Autowired JsonMapper mapper;

  private String create(String sam, String key) throws Exception {
    return body(
        json(
            post("/api/v1/datasets"),
            sam,
            q(
                "{'key':'"
                    + key
                    + "','name':'流量"
                    + key
                    + "','domain':'trade',"
                    + "'dataSource':'warehouse','table':'fct_traffic_di'}")));
  }

  private DatasetSpec draft(String view) {
    return mapper.readValue(
        mapper.writeValueAsString(JsonPath.read(view, "$.draft")), DatasetSpec.class);
  }

  /** The created draft plus dim_region and one metric. */
  private DatasetSpec modeled(String sam, String key, String metric) throws Exception {
    DatasetSpec d = draft(create(sam, key));
    String s =
        body(
            json(
                post("/api/v1/datasets/" + key + "/joins/suggest?table=dim_region"),
                sam,
                mapper.writeValueAsString(d)));
    JoinSuggestion js = mapper.readValue(s, JoinSuggestion.class);
    List<FieldSpec> fields = new ArrayList<>(d.fields());
    fields.addAll(js.fields());
    List<DatasetSpec.DimensionSpec> dims = new ArrayList<>(d.dimensions());
    dims.addAll(js.dimensions());
    d = d.withModel(List.of(js.join()), fields, dims);
    return new DatasetSpec(
        d.key(),
        d.name(),
        d.description(),
        d.domain(),
        d.dataSource(),
        d.grain(),
        d.freshnessSla(),
        d.base(),
        d.joins(),
        d.timeField(),
        d.fields(),
        d.dimensions(),
        List.of(
            new MetricSpec(
                metric,
                "浏览量" + key,
                List.of(),
                "",
                new AggSpec(AggFunction.SUM, "page_view"),
                null,
                null,
                List.of(),
                Additivity.ADDITIVE,
                "次",
                "number",
                Polarity.HIGHER_BETTER)));
  }

  @Test
  void stewardsModelPublishAskAndDeleteADataset() throws Exception {
    String sam = token("sam");
    String options = body(as(get("/api/v1/datasets/options"), sam));
    assertThat(JsonPath.<List<String>>read(options, "$.domains[*].key")).contains("trade");
    assertThat(JsonPath.<List<String>>read(options, "$.dataSources[*].key")).contains("warehouse");
    assertThat(
            JsonPath.<List<String>>read(
                options, "$.dimensions[?(@.key=='area')].rowPolicyAttribute"))
        .containsExactly("area");

    DatasetSpec d = modeled(sam, "traffic_api", "api_pv_total");
    String check =
        body(
            json(
                post("/api/v1/datasets/traffic_api/joins/check"),
                sam,
                mapper.writeValueAsString(Map.of("draft", d, "join", d.joins().get(0)))));
    assertThat(JsonPath.<Boolean>read(check, "$.lookupUnique")).isTrue();
    assertThat(JsonPath.<Double>read(check, "$.matchRate")).isEqualTo(1.0);

    mvc.perform(
            json(put("/api/v1/datasets/traffic_api?version=0"), sam, mapper.writeValueAsString(d)))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.status").value("DRAFT"))
        .andExpect(jsonPath("$.version").value(1));
    mvc.perform(
            json(put("/api/v1/datasets/traffic_api?version=0"), sam, mapper.writeValueAsString(d)))
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.details.currentVersion").value(1));

    String trial =
        body(
            json(
                post("/api/v1/datasets/traffic_api/metrics/api_pv_total/trial"),
                sam,
                mapper.writeValueAsString(d)));
    assertThat(JsonPath.<List<Object>>read(trial, "$.rows")).hasSize(7);
    String preview =
        body(json(post("/api/v1/datasets/traffic_api/preview"), sam, mapper.writeValueAsString(d)));
    assertThat(JsonPath.<List<String>>read(preview, "$.masked")).containsExactly("visitor_phone");
    String values =
        body(
            json(
                post("/api/v1/datasets/traffic_api/fields/channel/values"),
                sam,
                mapper.writeValueAsString(d)));
    assertThat(JsonPath.<List<String>>read(values, "$.values[*].value")).hasSize(4);

    String validation = body(as(post("/api/v1/datasets/traffic_api/validate"), sam));
    assertThat(JsonPath.<Boolean>read(validation, "$.publishable")).isTrue();
    assertThat(JsonPath.<List<String>>read(validation, "$.questions")).contains("上周浏览量traffic_api");

    mvc.perform(as(post("/api/v1/datasets/traffic_api/publish?version=1"), sam))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.dataset.status").value("PUBLISHED"))
        .andExpect(jsonPath("$.dataset.publishedVersion").value(1))
        .andExpect(jsonPath("$.modelVersion").isNumber());

    String answer =
        body(
            json(
                post("/api/v1/query"),
                sam,
                q(
                    "{'version':'sq/1','metrics':[{'metric':'api_pv_total'}],'dimensions':[{'dimension':'channel'}],"
                        + "'time':{'range':{'relative':'last_week'}}}")));
    assertThat(JsonPath.<List<Object>>read(answer, "$.rows")).hasSize(4);
    String catalog = body(as(get("/api/v1/semantic/catalog"), sam));
    assertThat(JsonPath.<List<String>>read(catalog, "$.metrics[*].key")).contains("api_pv_total");
    String datasources = body(as(get("/api/v1/datasources/warehouse/usage"), sam));
    assertThat(JsonPath.<List<String>>read(datasources, "$[*].key")).contains("traffic_api");

    String activity = body(as(get("/api/v1/datasets/traffic_api/activity"), sam));
    assertThat(JsonPath.<List<String>>read(activity, "$[*].action"))
        .contains("dataset.create", "dataset.save", "dataset.publish");

    // A dashboard that uses the dataset's metric blocks deletion until it is removed.
    String board =
        JsonPath.read(body(json(post("/api/v1/dashboards"), sam, q("{'title':'流量看板'}"))), "$.id");
    body(
        json(
            post("/api/v1/dashboards/" + board + "/widgets"),
            sam,
            q(
                "{'kind':'kpi','query':{'version':'sq/1','metrics':['api_pv_total'],"
                    + "'time':{'range':{'relative':'last_week'}}}}")));
    mvc.perform(as(delete("/api/v1/datasets/traffic_api"), sam))
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("流量看板")));
    mvc.perform(as(delete("/api/v1/dashboards/" + board), sam)).andExpect(status().isNoContent());

    mvc.perform(as(delete("/api/v1/datasets/traffic_api"), sam)).andExpect(status().isNoContent());
    catalog = body(as(get("/api/v1/semantic/catalog"), sam));
    assertThat(JsonPath.<List<String>>read(catalog, "$.metrics[*].key"))
        .doesNotContain("api_pv_total");
  }

  @Test
  void duplicateLookupKeysBlockPublishingWithLocatedIssues() throws Exception {
    String sam = token("sam");
    DatasetSpec d = modeled(sam, "traffic_dup", "dup_pv_total");
    List<JoinSpec> joins = new ArrayList<>(d.joins());
    joins.add(
        new JoinSpec(
            "dim_channel_group",
            "g",
            JoinType.LEFT,
            null,
            List.of(new KeyPair("channel", "channel"))));
    d = d.withModel(joins, d.fields(), d.dimensions());
    mvc.perform(
            json(put("/api/v1/datasets/traffic_dup?version=0"), sam, mapper.writeValueAsString(d)))
        .andExpect(status().isOk());

    mvc.perform(as(post("/api/v1/datasets/traffic_dup/publish?version=1"), sam))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.details.issues[0].target").value("join:g"));
    mvc.perform(as(delete("/api/v1/datasets/traffic_dup"), sam)).andExpect(status().isNoContent());
  }

  @Test
  void codeManagedDatasetsAreReadOnlyAndOthersAreRefused() throws Exception {
    String sam = token("sam");
    String list = body(as(get("/api/v1/datasets"), sam));
    assertThat(JsonPath.<List<String>>read(list, "$[?(@.key=='ds_trade')].status"))
        .containsExactly("CODE");
    String view = body(as(get("/api/v1/datasets/ds_trade"), sam));
    assertThat(JsonPath.<Boolean>read(view, "$.readOnly")).isTrue();
    mvc.perform(
            json(
                put("/api/v1/datasets/ds_trade?version=0"),
                sam,
                mapper.writeValueAsString(draft(view))))
        .andExpect(status().isForbidden());

    mvc.perform(
            json(
                post("/api/v1/datasets"),
                sam,
                q(
                    "{'key':'Bad Key','name':'x','domain':'trade','dataSource':'warehouse','table':'fct_traffic_di'}")))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.details.field").value("key"));

    for (String user : List.of("alice", "guest")) {
      mvc.perform(as(get("/api/v1/datasets"), token(user))).andExpect(status().isForbidden());
    }
  }

  @Test
  void calculatedFieldsAreCheckedAndGroupsPreviewed() throws Exception {
    String sam = token("sam");
    DatasetSpec d = draft(create(sam, "traffic_calc"));
    FieldSpec engaged =
        new FieldSpec(
            "engaged",
            "f",
            "",
            "",
            io.staffos.semantic.model.Enums.SemanticType.MEASURE,
            "有效访客数",
            "",
            0,
            false,
            null,
            false,
            DatasetSpec.Calc.expression("[访客数] - [跳出访客数]"));
    String check =
        body(
            json(
                post("/api/v1/datasets/traffic_calc/calc/check"),
                sam,
                mapper.writeValueAsString(Map.of("draft", d, "field", engaged))));
    assertThat(JsonPath.<String>read(check, "$.type")).isEqualTo("数字");
    assertThat(JsonPath.<List<String>>read(check, "$.samples")).isNotEmpty();

    FieldSpec wrong =
        new FieldSpec(
            "bad",
            "f",
            "",
            "",
            io.staffos.semantic.model.Enums.SemanticType.MEASURE,
            "错的",
            "",
            0,
            false,
            null,
            false,
            DatasetSpec.Calc.expression("[访客] + 1"));
    String bad =
        body(
            json(
                post("/api/v1/datasets/traffic_calc/calc/check"),
                sam,
                mapper.writeValueAsString(Map.of("draft", d, "field", wrong))));
    assertThat(JsonPath.<List<String>>read(bad, "$.issues[*].message"))
        .containsExactly("错的：第 1 个字符：未知字段「访客」");

    FieldSpec cat =
        new FieldSpec(
            "channel_cat",
            "f",
            "",
            "",
            io.staffos.semantic.model.Enums.SemanticType.DIMENSION,
            "渠道大类",
            "",
            0,
            false,
            null,
            false,
            new DatasetSpec.Calc(
                DatasetSpec.Calc.GROUP,
                null,
                "channel",
                "values",
                List.of(new DatasetSpec.Group("内容", List.of("直播", "推荐"))),
                List.of(),
                "其他"));
    String groups =
        body(
            json(
                post("/api/v1/datasets/traffic_calc/calc/groups"),
                sam,
                mapper.writeValueAsString(Map.of("draft", d, "field", cat))));
    assertThat(JsonPath.<List<String>>read(groups, "$[*].group"))
        .containsExactlyInAnyOrder("内容", "其他");

    mvc.perform(
            json(
                post("/api/v1/datasets/traffic_calc/calc/check"),
                token("alice"),
                mapper.writeValueAsString(Map.of("draft", d, "field", engaged))))
        .andExpect(status().isForbidden());
  }

  @Test
  void sqlDatasetCanBeCheckedCreatedAndRejectedOnDml() throws Exception {
    String sam = token("sam");
    String sql =
        "SELECT dt, region_code, channel, SUM(page_view) AS pv_sum "
            + "FROM fct_traffic_di GROUP BY dt, region_code, channel";

    String checked =
        body(
            json(
                post("/api/v1/datasets/sql/check"),
                sam,
                mapper.writeValueAsString(Map.of("dataSource", "warehouse", "sql", sql))));
    assertThat(JsonPath.<List<String>>read(checked, "$.columns[*].name"))
        .containsExactly("dt", "region_code", "channel", "pv_sum");
    assertThat(JsonPath.<List<Object>>read(checked, "$.rows")).isNotEmpty();

    // Non-SELECT DML must be rejected with 400
    mvc.perform(
            json(
                post("/api/v1/datasets/sql/check"),
                sam,
                mapper.writeValueAsString(
                    Map.of("dataSource", "warehouse", "sql", "DELETE FROM fct_traffic_di"))))
        .andExpect(status().isBadRequest());

    // Create SQL dataset and verify round-trip
    String created =
        body(
            json(
                post("/api/v1/datasets"),
                sam,
                mapper.writeValueAsString(
                    Map.of(
                        "key",
                        "sql_api_ds",
                        "name",
                        "SQL 流量汇总",
                        "domain",
                        "trade",
                        "dataSource",
                        "warehouse",
                        "table",
                        "",
                        "sql",
                        sql))));
    assertThat(JsonPath.<String>read(created, "$.draft.base.sql")).isEqualTo(sql);
    assertThat(JsonPath.<String>read(created, "$.draft.timeField")).isEqualTo("dt");

    // Clean up
    mvc.perform(as(delete("/api/v1/datasets/sql_api_ds"), sam)).andExpect(status().isNoContent());
  }
}
