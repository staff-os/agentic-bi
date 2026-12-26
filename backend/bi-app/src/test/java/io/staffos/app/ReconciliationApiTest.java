package io.staffos.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import io.staffos.app.intelligence.ReconciliationTasks;
import io.staffos.modeling.DatasetSpec;
import io.staffos.modeling.DatasetSpec.AggSpec;
import io.staffos.modeling.DatasetSpec.MetricSpec;
import io.staffos.semantic.model.Enums.Additivity;
import io.staffos.semantic.model.Enums.AggFunction;
import io.staffos.semantic.model.Enums.Polarity;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.TestPropertySource;
import tools.jackson.databind.json.JsonMapper;

@TestPropertySource(
        properties = {
            "spring.datasource.url=jdbc:h2:mem:reconciliation;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH;DB_CLOSE_DELAY=-1",
            "bi.reconciliation.tick=PT12H",
            "BI_NEO4J_URL=",
            "BI_PGVECTOR_ENABLED=false"
        })
class ReconciliationApiTest extends ApiTestSupport {
    static final String ROOT = "/api/v1/reconciliations";
    static final String RUN = "/api/v1/reconciliation-runs/";
    @Autowired JsonMapper mapper;
    @Autowired ReconciliationTasks worker;

    private String publish(String token, String key, String values) throws Exception {
        var data =
                new MockMultipartFile(
                        "file",
                        key + ".csv",
                        "text/csv",
                        ("日期,片区,金额\n" + values).getBytes(StandardCharsets.UTF_8));
        mvc.perform(
                        multipart("/api/v1/datasources/upload")
                                .file(data)
                                .param("key", key + "_file")
                                .param("name", key + "文件")
                                .header("Authorization", "Bearer " + token))
                .andExpect(status().isCreated());
        String base = "/api/v1/datasets";
        String request =
                mapper.writeValueAsString(
                        Map.of(
                                "key",
                                key,
                                "name",
                                key,
                                "domain",
                                "trade",
                                "dataSource",
                                key + "_file",
                                "table",
                                "uploaded_data"));
        var created = body(json(post(base), token, request));
        var d = mapper.treeToValue(mapper.readTree(created).path("draft"), DatasetSpec.class);
        var spec =
                new DatasetSpec(
                        d.key(),
                        d.name(),
                        d.description(),
                        d.domain(),
                        d.dataSource(),
                        "日和片区",
                        "",
                        d.base(),
                        d.joins(),
                        d.timeField(),
                        d.fields(),
                        d.dimensions(),
                        List.of(
                                new MetricSpec(
                                        key + "_paid",
                                        key + "金额",
                                        List.of(),
                                        "",
                                        new AggSpec(AggFunction.SUM, "field_3"),
                                        null,
                                        null,
                                        List.of(),
                                        Additivity.ADDITIVE,
                                        "CNY",
                                        "currency",
                                        Polarity.HIGHER_BETTER)),
                        List.of());
        mvc.perform(
                        json(
                                put(base + "/" + key + "?version=0"),
                                token,
                                mapper.writeValueAsString(spec)))
                .andExpect(status().isOk());
        mvc.perform(as(post(base + "/" + key + "/publish?version=1"), token))
                .andExpect(status().isOk());
        return d.fields().get(1).dimension();
    }

    private String queue(String token, String path, String key) throws Exception {
        var response =
                mvc.perform(
                                json(post(path + "/runs"), token, q("{'rev':1}"))
                                        .header("Idempotency-Key", key))
                        .andExpect(status().isAccepted())
                        .andReturn()
                        .getResponse()
                        .getContentAsString();
        return JsonPath.read(response, "$.id");
    }

    @Test
    void twoFrozenFilesRunAsTheInitiator() throws Exception {
        String sam = token("sam");
        String ada = token("ada");
        String actual =
                publish(
                        sam,
                        "monthly_flow",
                        "2026-03-10,E,40\n2026-03-15,S,60\n2026-03-20,S,120\n");
        String control =
                publish(
                        sam,
                        "monthly_book",
                        "2026-03-31,E,180\n2026-03-31,S,40\n2026-03-31,__TOTAL__,220\n");
        String request =
                mapper.writeValueAsString(
                                Map.of(
                                        "metric",
                                        "monthly_flow_paid",
                                        "controlDataset",
                                        "monthly_book",
                                        "controlMetric",
                                        "monthly_book_paid",
                                        "groupKey",
                                        actual,
                                        "controlKey",
                                        control,
                                        "period",
                                        "2026-03",
                                        "unit",
                                        "CNY",
                                        "scale",
                                        2,
                                        "rounding",
                                        "HALF_UP",
                                        "scopeRef",
                                        "ALL"))
                        .replace("}", ",\"batch\":\"march-closed\"}");
        mvc.perform(as(get(ROOT), token("alice"))).andExpect(status().isForbidden());
        String created =
                mvc.perform(json(post(ROOT), sam, request))
                        .andExpect(status().isOk())
                        .andReturn()
                        .getResponse()
                        .getContentAsString();
        String path = ROOT + "/" + JsonPath.read(created, "$.id");
        String freeze = q("{'expectedRev':1,'sourceAttestation':'separate-ledger-3'}");
        mvc.perform(json(post(path + "/freeze"), sam, freeze)).andExpect(status().isForbidden());
        mvc.perform(json(post(path + "/freeze"), ada, freeze)).andExpect(status().isOk());
        mvc.perform(json(post(path + "/freeze"), ada, freeze)).andExpect(status().isConflict());
        var cancelled = queue(sam, path, "march-cancel");
        mvc.perform(json(post(RUN + cancelled + "/cancel"), sam, q("{'expectedAttempt':0}")))
                .andExpect(jsonPath("$.state").value("CANCELLED"));
        String run = queue(sam, path, "march-test");
        assertThat(queue(sam, path, "march-test")).isEqualTo(run);
        worker.dispatch();
        long deadline = System.nanoTime() + Duration.ofSeconds(25).toNanos();
        while (System.nanoTime() < deadline) {
            var row = mapper.readTree(body(as(get(RUN + run), sam)));
            if (!"RUNNING".equals(row.path("state").asString()) && !row.path("details").isEmpty()) {
                break;
            }
            Thread.sleep(100);
        }
        mvc.perform(as(get(RUN + run), sam))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.state").value("MISMATCH"))
                .andExpect(jsonPath("$.counts.different").value(2))
                .andExpect(jsonPath("$.counts.totalMatches").value(true));
        mvc.perform(as(get(RUN + run), ada)).andExpect(status().isNotFound());
        mvc.perform(json(post(RUN + run + "/cancel"), sam, q("{'expectedAttempt':1}")))
                .andExpect(status().isConflict());
    }
}
