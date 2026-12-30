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
class ReconciliationApiTest extends IsolatedApiTestSupport {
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
                                        Polarity.HIGHER_BETTER,
                                        null)),
                        List.of(),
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
    void dataValidationUsesTheFrozenFileAndBlocksDuplicateIdentities() throws Exception {
        String sam = token("sam");
        String ada = token("ada");
        publish(sam, "validate_file", "2026-03-10,E,40\n2026-03-15,S,60\n2026-03-20,S,120\n");
        String root = "/api/v1/ontology";
        String object =
                q(
                        """
                        {'definition':{'id':'','revision':0,'kind':'OBJECT','key':'verify_ledger','label':'回款记录','domain':'trade','dataset':'validate_file',
                          'identityFields':['field_2'],'grain':'按片区','metricRefs':['validate_file_paid'],'stewardRef':'sam'}}
                        """);
        var response =
                mvc.perform(json(post(root + "/drafts"), sam, object))
                        .andExpect(status().isOk())
                        .andReturn()
                        .getResponse();
        String id = JsonPath.read(response.getContentAsString(), "$.id");
        validateFile(root, ada, id, 1, "FAILED");
        String corrected =
                object.replace("field_2", "field_1").replaceFirst("\\{", "{\"expectedRev\":1,");
        mvc.perform(json(put(root + "/drafts/" + id), sam, corrected)).andExpect(status().isOk());
        validateFile(root, ada, id, 2, "REVIEWABLE");
    }

    private void validateFile(String root, String ada, String id, int rev, String expected)
            throws Exception {
        var manifest =
                mapper.writeValueAsString(
                        Map.of(
                                "members",
                                List.of(Map.of("id", id, "expectedRev", rev)),
                                "refreshReferences",
                                false));
        var r =
                mvc.perform(
                                json(post(root + "/bundles"), ada, manifest)
                                        .header("Idempotency-Key", "book-check-" + rev))
                        .andExpect(status().isOk())
                        .andReturn();
        String bundle = JsonPath.read(r.getResponse().getContentAsString(), "$.id");
        var v =
                mvc.perform(
                                json(
                                                post(root + "/releases/" + bundle + "/validate"),
                                                ada,
                                                q("{'expectedRev':1,'mode':'DATA'}"))
                                        .header("Idempotency-Key", "book-run-" + rev))
                        .andExpect(status().isAccepted())
                        .andReturn();
        String path =
                root
                        + "/validations/"
                        + JsonPath.read(v.getResponse().getContentAsString(), "$.id");
        long until = System.nanoTime() + Duration.ofSeconds(25).toNanos();
        while (System.nanoTime() < until
                && mapper.readTree(body(as(get(path), ada)))
                        .path("state")
                        .asString()
                        .equals("RUNNING")) {
            Thread.sleep(80);
        }
        mvc.perform(as(get(path), ada)).andExpect(jsonPath("$.state").value(expected));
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
        // 管理员不能看到发起人的核对差异，亲自核对相同冻结批次后只展示本人的计数。
        String health = "/api/v1/diagnostics/data-health";
        mvc.perform(as(get(health), ada)).andExpect(jsonPath("$.balances").isEmpty());
        String own = queue(ada, path, "march-health");
        worker.dispatch();
        long limit = System.nanoTime() + Duration.ofSeconds(25).toNanos();
        while (System.nanoTime() < limit) {
            if (body(as(get(RUN + own), ada)).contains("MISMATCH")) {
                break;
            }
            Thread.sleep(80);
        }
        var digest =
                mvc.perform(as(get(health), ada))
                        .andExpect(status().isOk())
                        .andExpect(jsonPath("$.balances[0].state").value("MISMATCH"))
                        .andExpect(jsonPath("$.balances[0].different").value(2))
                        .andReturn()
                        .getResponse()
                        .getContentAsString();
        assertThat(digest)
                .doesNotContain("march-closed", "separate-ledger-3", "__TOTAL__", own, run);
        mvc.perform(json(post(RUN + run + "/cancel"), sam, q("{'expectedAttempt':1}")))
                .andExpect(status().isConflict());
    }
}
