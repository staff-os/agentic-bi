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

    @Autowired io.staffos.app.store.FileSources files;
    @Autowired io.staffos.agent.AgentService agent;
    @Autowired io.staffos.app.store.SharedSemantics semantics;
    @Autowired org.springframework.jdbc.core.simple.JdbcClient jdbc;

    @Test
    void uploadModelQueryAndShareSnapshot(@org.junit.jupiter.api.io.TempDir java.nio.file.Path dir)
            throws Exception {
        var token = token("sam");
        var data =
                new org.springframework.mock.web.MockMultipartFile(
                        "file",
                        "network.csv",
                        "text/csv",
                        "日期,设备,流量\n2026-12-02,路由器,20\n2026-12-09,路由器,35\n"
                                .getBytes(java.nio.charset.StandardCharsets.UTF_8));
        var endpoint = "/api/v1/datasources/upload";
        mvc.perform(
                        org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                                .multipart(endpoint)
                                .file(data)
                                .param("key", "network_csv")
                                .param("name", "设备日志")
                                .header("Authorization", "Bearer " + token("alice")))
                .andExpect(status().isForbidden());
        var base = semantics.current();
        var replica = new io.staffos.app.store.SharedSemantics(base, jdbc, mapper);
        replica.start();
        mvc.perform(
                        org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                                .multipart(endpoint)
                                .file(data)
                                .param("key", "network_csv")
                                .param("name", "设备日志")
                                .header("Authorization", "Bearer " + token))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.syncState").value("IDLE"))
                .andExpect(jsonPath("$.lastSync.tables").value(1));
        files.close();
        String preview =
                body(
                        as(
                                get(
                                        "/api/v1/datasources/network_csv/preview?schema=public&name=uploaded_data"),
                                token));
        assertThat(preview).contains("路由器");
        String created =
                body(
                        json(
                                post("/api/v1/datasets"),
                                token,
                                q(
                                        "{'key':'network_model','name':'设备流量','domain':'trade','dataSource':'network_csv','table':'uploaded_data'}")));
        var draft = draft(created);
        assertThat(draft.timeField()).isEqualTo("field_1");
        assertThat(draft.fields().get(1).name()).isEqualTo("设备");
        mvc.perform(
                        json(
                                post("/api/v1/datasets/network_model/model-suggestions?version=0"),
                                token,
                                mapper.writeValueAsString(draft)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.timeField").value("field_1"))
                .andExpect(jsonPath("$.metrics").isEmpty())
                .andExpect(jsonPath("$.relations").isEmpty())
                .andExpect(
                        jsonPath("$.warnings[0]")
                                .value(org.hamcrest.Matchers.containsString("不推断表关联")));
        var spec =
                new DatasetSpec(
                        draft.key(),
                        draft.name(),
                        draft.description(),
                        draft.domain(),
                        draft.dataSource(),
                        "日和设备",
                        "",
                        draft.base(),
                        draft.joins(),
                        draft.timeField(),
                        draft.fields(),
                        draft.dimensions(),
                        List.of(
                                new MetricSpec(
                                        "network_bytes",
                                        "设备总流量",
                                        List.of(),
                                        "",
                                        new AggSpec(AggFunction.SUM, "field_3"),
                                        null,
                                        null,
                                        List.of(),
                                        Additivity.ADDITIVE,
                                        "MB",
                                        "number",
                                        Polarity.HIGHER_BETTER,
                                        null)),
                        List.of(),
                        List.of());
        body(
                json(
                        put("/api/v1/datasets/network_model?version=0"),
                        token,
                        mapper.writeValueAsString(spec)));
        body(as(post("/api/v1/datasets/network_model/publish?version=1"), token));
        replica.refresh();
        assertThat(replica.current().metric("network_bytes")).isPresent();
        assertThat(replica.current().version()).isEqualTo(semantics.current().version());
        String answer =
                body(
                        json(
                                post("/api/v1/query"),
                                token,
                                q(
                                        "{'version':'semq/v1','metrics':[{'metric':'network_bytes'}],'time':{'range':{'relative':'last_week'}}}")));
        assertThat(JsonPath.<Number>read(answer, "$.rows[0].network_bytes").intValue())
                .isEqualTo(35);
        var scope =
                new io.staffos.common.Scope(
                        "t1", "default", "sam", java.util.Set.of("admin"), Map.of(), 3);
        var run =
                agent.runSkill(
                        "weekly-business-report",
                        Map.of("metrics", List.of("network_bytes"), "title", "设备周报"),
                        scope);
        assertThat(run.nodes().toString()).contains("drill:").doesNotContain("drill:area", "gmv");
        assertThat(run.review().passed()).isTrue();
        assertThat(run.report().title()).isEqualTo("设备周报");
        checkUpdates(token, dir);
        var cities =
                new org.springframework.mock.web.MockMultipartFile(
                        "file",
                        "cities.csv",
                        "text/csv",
                        "日期,城市,客流\n2026-12-09,杭州,37\n2026-12-10,上海,51\n"
                                .getBytes(java.nio.charset.StandardCharsets.UTF_8));
        mvc.perform(
                        org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                                .multipart(endpoint)
                                .file(cities)
                                .param("key", "qa_city")
                                .param("name", "城市记录")
                                .header("Authorization", "Bearer " + token))
                .andExpect(status().isCreated());
        var area =
                draft(
                        body(
                                json(
                                        post("/api/v1/datasets"),
                                        token,
                                        q(
                                                "{'key':'qa_city_model','name':'城市数据','domain':'trade','dataSource':'qa_city','table':'uploaded_data'}"))));
        String cityDim = area.fields().get(1).dimension();
        assertThat(cityDim).isNotEqualTo(draft.fields().get(1).dimension());
        mvc.perform(as(post("/api/v1/datasets/qa_city_model/publish?version=0"), token))
                .andExpect(status().isOk());
        assertThat(semantics.current().dimension(cityDim).orElseThrow().name()).isEqualTo("城市");
        assertThat(
                        semantics
                                .current()
                                .dimension(draft.fields().get(1).dimension())
                                .orElseThrow()
                                .name())
                .isEqualTo("设备");
        mvc.perform(as(delete("/api/v1/datasources/qa_city"), token))
                .andExpect(status().isConflict());
        assertThat(semantics.current().dataSource("qa_city")).isPresent();
        mvc.perform(as(delete("/api/v1/datasets/qa_city_model"), token))
                .andExpect(status().isNoContent());
        mvc.perform(as(delete("/api/v1/datasources/qa_city"), token))
                .andExpect(status().isNoContent());
        replica.refresh();
        assertThat(replica.current().dataSource("qa_city")).isEmpty();
        assertThat(replica.current().dataSource("network_csv")).isPresent();
        body(as(delete("/api/v1/datasets/network_model"), token));
        replica.refresh();
        assertThat(replica.current().metric("network_bytes")).isEmpty();
        mvc.perform(as(delete("/api/v1/datasources/network_csv"), token))
                .andExpect(status().isNoContent());
        replica.refresh();
        assertThat(replica.current().dataSource("network_csv")).isEmpty();
        assertThat(replica.current().dataSource("warehouse")).isPresent();
        var cold = new io.staffos.app.store.SharedSemantics(base, jdbc, mapper);
        cold.start();
        assertThat(cold.current().dataSource("network_csv")).isEmpty();
    }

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
        return modeled(sam, key, metric, "page_view");
    }

    private DatasetSpec modeled(String sam, String key, String metric, String measure)
            throws Exception {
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
                                new AggSpec(AggFunction.SUM, measure),
                                null,
                                null,
                                List.of(),
                                Additivity.ADDITIVE,
                                "次",
                                "number",
                                Polarity.HIGHER_BETTER,
                                null)),
                List.of(),
                List.of());
    }

    @Test
    void impactReportsBrokenWidgetBeforeMetricRemovalWithoutPublishing() throws Exception {
        String sam = token("sam");
        String ds = "impact_remove";
        String path = "/api/v1/datasets/" + ds;
        String board = null;
        try {
            var draft = modeled(sam, ds, "impact_total");
            body(json(put(path + "?version=0"), sam, mapper.writeValueAsString(draft)));
            mvc.perform(as(post(path + "/publish?version=1"), sam)).andExpect(status().isOk());
            board =
                    JsonPath.read(
                            body(json(post("/api/v1/dashboards"), sam, q("{'title':'移除指标前核验'}"))),
                            "$.id");
            mvc.perform(
                            json(
                                    post("/api/v1/dashboards/" + board + "/widgets"),
                                    sam,
                                    q(
                                            "{'kind':'kpi','query':{'version':'semq/v1','metrics':['impact_total'],'time':{'range':{'relative':'last_week'}}}}")))
                    .andExpect(status().is2xxSuccessful());
            var candidate = mapper.valueToTree(draft).deepCopy();
            ((tools.jackson.databind.node.ObjectNode) candidate).putArray("metrics");
            var current = mapper.readTree(body(as(get(path), sam))).get("version").asLong();
            var saved =
                    body(
                            json(
                                    put(path + "?version=" + current),
                                    sam,
                                    mapper.writeValueAsString(candidate)));
            var target =
                    Map.of(
                            "type",
                            "dataset",
                            "key",
                            ds,
                            "version",
                            mapper.readTree(saved).get("version").asLong());
            var preview =
                    body(
                            json(
                                    post("/api/v1/semantic/impact/preview"),
                                    sam,
                                    mapper.writeValueAsString(target)));
            assertThat(preview).contains("移除指标前核验", "impact_total");
            var request =
                    mapper.writeValueAsString(
                            Map.of(
                                    "target",
                                    target,
                                    "previewId",
                                    JsonPath.<String>read(preview, "$.previewId"),
                                    "ids",
                                    JsonPath.<List<String>>read(
                                            preview, "$.items[?(@.kind == 'draft')].id")));
            assertThat(body(json(post("/api/v1/semantic/impact/validate"), sam, request)))
                    .contains("REGRESSION");
            assertThat(semantics.current().metric("impact_total")).isPresent();
        } finally {
            if (board != null) {
                body(as(delete("/api/v1/dashboards/" + board), sam));
            }
            body(as(delete(path), sam));
        }
    }

    @Test
    void stewardsModelPublishAskAndDeleteADataset() throws Exception {
        String sam = token("sam");
        String options = body(as(get("/api/v1/datasets/options"), sam));
        assertThat(JsonPath.<List<String>>read(options, "$.domains[*].key")).contains("trade");
        assertThat(JsonPath.<List<String>>read(options, "$.dataSources[*].key"))
                .contains("warehouse");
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
                                mapper.writeValueAsString(
                                        Map.of("draft", d, "join", d.joins().get(0)))));
        assertThat(JsonPath.<Boolean>read(check, "$.lookupUnique")).isTrue();
        assertThat(JsonPath.<Double>read(check, "$.matchRate")).isEqualTo(1.0);

        mvc.perform(
                        json(
                                put("/api/v1/datasets/traffic_api?version=0"),
                                sam,
                                mapper.writeValueAsString(d)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("DRAFT"))
                .andExpect(jsonPath("$.version").value(1));
        mvc.perform(
                        json(
                                put("/api/v1/datasets/traffic_api?version=0"),
                                sam,
                                mapper.writeValueAsString(d)))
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
                body(
                        json(
                                post("/api/v1/datasets/traffic_api/preview"),
                                sam,
                                mapper.writeValueAsString(d)));
        assertThat(JsonPath.<List<String>>read(preview, "$.masked"))
                .containsExactly("visitor_phone");
        String values =
                body(
                        json(
                                post("/api/v1/datasets/traffic_api/fields/channel/values"),
                                sam,
                                mapper.writeValueAsString(d)));
        assertThat(JsonPath.<List<String>>read(values, "$.values[*].value")).hasSize(4);

        String validation = body(as(post("/api/v1/datasets/traffic_api/validate"), sam));
        assertThat(JsonPath.<Boolean>read(validation, "$.publishable")).isTrue();
        assertThat(JsonPath.<List<String>>read(validation, "$.questions"))
                .contains("上周浏览量traffic_api");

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
                                        "{'version':'semq/v1','metrics':[{'metric':'api_pv_total'}],'dimensions':[{'dimension':'channel'}],"
                                            + "'time':{'range':{'relative':'last_week'}}}")));
        assertThat(JsonPath.<List<Object>>read(answer, "$.rows")).hasSize(4);
        String catalog = body(as(get("/api/v1/semantic/catalog"), sam));
        assertThat(JsonPath.<List<String>>read(catalog, "$.metrics[*].key"))
                .contains("api_pv_total");
        String datasources = body(as(get("/api/v1/datasources/warehouse/usage"), sam));
        assertThat(JsonPath.<List<String>>read(datasources, "$[*].key")).contains("traffic_api");

        String activity = body(as(get("/api/v1/datasets/traffic_api/activity"), sam));
        assertThat(JsonPath.<List<String>>read(activity, "$[*].action"))
                .contains("dataset.create", "dataset.save", "dataset.publish");

        // A dashboard that uses the dataset's metric blocks deletion until it is removed.
        String board =
                JsonPath.read(
                        body(json(post("/api/v1/dashboards"), sam, q("{'title':'流量看板'}"))), "$.id");
        body(
                json(
                        post("/api/v1/dashboards/" + board + "/widgets"),
                        sam,
                        q(
                                "{'kind':'kpi','query':{'version':'semq/v1','metrics':['api_pv_total'],"
                                    + "'time':{'range':{'relative':'last_week'}}}}")));
        mvc.perform(as(delete("/api/v1/datasets/traffic_api"), sam))
                .andExpect(status().isConflict())
                .andExpect(
                        jsonPath("$.message").value(org.hamcrest.Matchers.containsString("流量看板")));
        mvc.perform(as(delete("/api/v1/dashboards/" + board), sam))
                .andExpect(status().isNoContent());

        mvc.perform(as(delete("/api/v1/datasets/traffic_api"), sam))
                .andExpect(status().isNoContent());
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
                        json(
                                put("/api/v1/datasets/traffic_dup?version=0"),
                                sam,
                                mapper.writeValueAsString(d)))
                .andExpect(status().isOk());

        mvc.perform(as(post("/api/v1/datasets/traffic_dup/publish?version=1"), sam))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.details.issues[0].target").value("join:g"));
        mvc.perform(as(delete("/api/v1/datasets/traffic_dup"), sam))
                .andExpect(status().isNoContent());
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
                                        "{'key':'Bad"
                                            + " Key','name':'x','domain':'trade','dataSource':'warehouse','table':'fct_traffic_di'}")))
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
                                mapper.writeValueAsString(
                                        Map.of("dataSource", "warehouse", "sql", sql))));
        assertThat(JsonPath.<List<String>>read(checked, "$.columns[*].name"))
                .containsExactly("dt", "region_code", "channel", "pv_sum");
        assertThat(JsonPath.<List<Object>>read(checked, "$.rows")).isNotEmpty();

        // Non-SELECT DML must be rejected with 400
        mvc.perform(
                        json(
                                post("/api/v1/datasets/sql/check"),
                                sam,
                                mapper.writeValueAsString(
                                        Map.of(
                                                "dataSource",
                                                "warehouse",
                                                "sql",
                                                "DELETE FROM fct_traffic_di"))))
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
        mvc.perform(as(delete("/api/v1/datasets/sql_api_ds"), sam))
                .andExpect(status().isNoContent());
    }

    private void checkUpdates(String token, java.nio.file.Path dir) throws Exception {
        var target =
                files.targets().stream()
                        .filter(x -> x.key().equals("network_csv"))
                        .findFirst()
                        .orElseThrow();
        long v = target.version();
        var other =
                new io.staffos.app.store.FileSources(
                        jdbc,
                        mapper,
                        new io.staffos.app.store.JdbcFreshnessStore(jdbc, mapper),
                        new io.staffos.app.store.SnapshotParts(jdbc, mapper));
        var pool = other.pool(target.token());
        try {
            mvc.perform(uploadChange(token("alice"), v, "APPEND", "日期,设备,流量\n2026-12-09,路由器,5"))
                    .andExpect(status().isForbidden());
            mvc.perform(uploadChange(token, v, "REPLACE", "设备,日期,流量\n路由器,2026-12-09,10"))
                    .andExpect(status().isBadRequest());
            mvc.perform(uploadChange(token, v, "REPLACE", "日期,设备,流量\n2026-12-09,路由器,无效"))
                    .andExpect(status().isBadRequest());
            mvc.perform(uploadChange(token, v, "APPEND", "日期,设备,流量\n2026-12-09,路由器,5"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.rows").value(3));
            assertThat(total(token)).isEqualTo(40);
            assertThat(other.pool(target.token())).isNotSameAs(pool);
            mvc.perform(uploadChange(token, v, "APPEND", "日期,设备,流量\n2026-12-09,路由器,5"))
                    .andExpect(status().isConflict());
            mvc.perform(uploadChange(token, v + 1, "REPLACE", "日期,设备,流量\n2026-12-09,路由器,16"))
                    .andExpect(status().isOk());
            assertThat(total(token)).isEqualTo(16);
            var path = dir.resolve(target.token() + ".csv");
            var job = new io.staffos.app.jobs.FileRefreshJob(files, dir.toString());
            java.nio.file.Files.writeString(path, "日期,设备,流量\n2026-12-09,路由器,72");
            job.tick();
            job.tick();
            assertThat(total(token)).isEqualTo(72);
            java.nio.file.Files.writeString(path, "错误表头\n123");
            job.tick();
            assertThat(total(token)).isEqualTo(72);
            checkRestore(token);
        } finally {
            other.close();
        }
    }

    /** 恢复到覆盖前的内容，再撤销恢复。历史按从新到旧排列，只保留最近 5 份。 */
    private void checkRestore(String token) throws Exception {
        String url = "/api/v1/datasources/network_csv";
        String view = body(as(get(url + "/file"), token));
        assertThat(JsonPath.<List<Integer>>read(view, "$.versions[*].rows"))
                .containsExactly(1, 3, 2);
        assertThat(JsonPath.<String>read(view, "$.versions[0].fileName")).isEqualTo("new.csv");
        assertThat(JsonPath.<String>read(view, "$.versions[0].savedBy")).isEqualTo("sam");
        long before = JsonPath.<Number>read(view, "$.versions[1].revision").longValue();
        long v = JsonPath.<Number>read(body(as(get(url), token)), "$.version").longValue();
        String restore = url + "/file/restore?revision=" + before + "&version=";
        mvc.perform(as(post(restore + v), token("alice"))).andExpect(status().isForbidden());
        mvc.perform(as(post(restore + (v - 1)), token)).andExpect(status().isConflict());
        mvc.perform(as(post(restore + v), token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.rows").value(3));
        assertThat(total(token)).isEqualTo(40);
        mvc.perform(as(post(url + "/file/restore?revision=999&version=" + (v + 1)), token))
                .andExpect(status().isNotFound());

        view = body(as(get(url + "/file"), token));
        long undo = JsonPath.<Number>read(view, "$.versions[0].revision").longValue();
        assertThat(JsonPath.<String>read(view, "$.versions[0].savedBy")).isEqualTo("file-refresh");
        mvc.perform(as(post(url + "/file/restore?revision=" + undo + "&version=" + (v + 1)), token))
                .andExpect(status().isOk());
        assertThat(total(token)).isEqualTo(72);
        for (int i = 0; i < 3; i++) {
            mvc.perform(uploadChange(token, v + 2 + i, "APPEND", "日期,设备,流量\n2026-12-09,路由器," + i))
                    .andExpect(status().isOk());
        }
        view = body(as(get(url + "/file"), token));
        assertThat(JsonPath.<List<Object>>read(view, "$.versions")).hasSize(5);
    }

    private org.springframework.test.web.servlet.request.MockMultipartHttpServletRequestBuilder
            uploadChange(String token, long v, String mode, String rows) {
        return org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart(
                        "/api/v1/datasources/network_csv/file")
                .file(
                        new org.springframework.mock.web.MockMultipartFile(
                                "file",
                                "new.csv",
                                "text/csv",
                                rows.getBytes(java.nio.charset.StandardCharsets.UTF_8)))
                .param("mode", mode)
                .param("version", String.valueOf(v))
                .header("Authorization", "Bearer " + token);
    }

    private int total(String token) throws Exception {
        String answer =
                body(
                        json(
                                post("/api/v1/query"),
                                token,
                                q(
                                        "{'version':'semq/v1','metrics':[{'metric':'network_bytes'}],'time':{'range':{'relative':'last_week'}}}")));
        return JsonPath.<Number>read(answer, "$.rows[0].network_bytes").intValue();
    }

    @Test
    void tracesNestedCalculationsAfterPublication() throws Exception {
        String sam = token("sam");
        String path = "/api/v1/datasets/trace_nested";
        var draft = modeled(sam, "trace_nested", "trace_total", "scaled_views");
        try {
            List<FieldSpec> fields = new ArrayList<>(draft.fields());
            fields.add(traceCalculation("raw_views", "原始浏览", "[page_view]"));
            fields.add(traceCalculation("scaled_views", "双倍浏览", "[raw_views] * 2"));
            var spec = draft.withModel(draft.joins(), fields, draft.dimensions());
            body(json(put(path + "?version=0"), sam, mapper.writeValueAsString(spec)));
            mvc.perform(as(post(path + "/publish?version=1"), sam)).andExpect(status().isOk());
            String query =
                    q(
                            "{'version':'semq/v1','metrics':['trace_total'],'time':{'range':{'relative':'last_week'}}}");
            var answer = body(json(post("/api/v1/query"), sam, query));
            assertThat(JsonPath.<List<String>>read(answer, "$.lineage.fields[0].inputs[*].parent"))
                    .containsExactly("scaled_views", "raw_views");
            assertThat(JsonPath.<List<String>>read(answer, "$.lineage.fields[0].inputs[*].key"))
                    .containsExactly("raw_views", "page_view");
            var restricted = body(json(post("/api/v1/query"), token("alice"), query));
            assertThat(
                            JsonPath.<List<String>>read(
                                    restricted, "$.lineage.fields[0].inputs[*].column"))
                    .containsExactly("", "");
        } finally {
            mvc.perform(as(delete(path), sam));
        }
    }

    private FieldSpec traceCalculation(String key, String name, String expression) {
        return new FieldSpec(
                key,
                "f",
                "",
                "",
                io.staffos.semantic.model.Enums.SemanticType.MEASURE,
                name,
                "",
                0,
                false,
                null,
                false,
                DatasetSpec.Calc.expression(expression));
    }
}
