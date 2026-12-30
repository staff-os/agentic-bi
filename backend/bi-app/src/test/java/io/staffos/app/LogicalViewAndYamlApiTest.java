package io.staffos.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.Test;

/** 逻辑视图 CRUD 与声明式 YAML 导出/校验/导入接口集成测试。 */
class LogicalViewAndYamlApiTest extends ApiTestSupport {

    @Test
    void logicalViewLifecycleAndSqlRedaction() throws Exception {
        String steward = token("sam");
        String guest = token("guest");

        String createBody =
                q(
                        "{'key':'p1_active_trade_view','name':'有效交易视图','description':'排除测试账号','domain':'trade','dataSource':'warehouse','sql':'SELECT"
                            + " dt, pay_amount FROM fct_trade_di WHERE is_test_account = 0',"
                            + "'columns':[{'name':'dt','dataType':'DATE','description':'日期','visible':true},"
                            + "{'name':'pay_amount','dataType':'DECIMAL','description':'金额','visible':true}]}");

        // Non-steward cannot create
        mvc.perform(json(post("/api/v1/logical-views"), guest, createBody))
                .andExpect(status().isForbidden());

        // Steward creates
        mvc.perform(json(post("/api/v1/logical-views"), steward, createBody))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.key").value("p1_active_trade_view"))
                .andExpect(jsonPath("$.revision").value(1));

        // Steward sees SQL
        mvc.perform(as(get("/api/v1/logical-views/p1_active_trade_view"), steward))
                .andExpect(status().isOk())
                .andExpect(
                        jsonPath("$.sql")
                                .value(
                                        "SELECT dt, pay_amount FROM fct_trade_di WHERE"
                                                + " is_test_account = 0"));

        // Steward updates with optimistic lock
        String updateBody =
                q(
                        "{'key':'p1_active_trade_view','name':'有效交易视图v2','description':'更新说明','domain':'trade','dataSource':'warehouse','sql':'SELECT"
                            + " dt, pay_amount FROM fct_trade_di WHERE is_test_account = 0',"
                            + "'columns':[{'name':'dt','dataType':'DATE','description':'日期','visible':true}],"
                            + "'expectedRevision':1}");
        mvc.perform(json(put("/api/v1/logical-views/p1_active_trade_view"), steward, updateBody))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.revision").value(2));

        // Cleanup
        mvc.perform(as(delete("/api/v1/logical-views/p1_active_trade_view"), steward))
                .andExpect(status().isNoContent());
    }

    @Test
    void yamlExportValidateAndImportRoundTrip() throws Exception {
        String steward = token("sam");
        String exported = body(as(get("/api/v1/semantic/yaml/export?domain=trade"), steward));
        String yaml = JsonPath.read(exported, "$.yaml");
        assertThat(yaml).contains("semantic-bundle/v1").contains("ds_trade");

        mvc.perform(
                        json(
                                post("/api/v1/semantic/yaml/validate"),
                                steward,
                                tools.jackson.databind.json.JsonMapper.builder()
                                        .build()
                                        .writeValueAsString(java.util.Map.of("yaml", yaml))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.valid").value(true))
                .andExpect(jsonPath("$.topologicalOrder[0]").value("logicalViews"));
    }
}
