package io.staffos.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.staffos.datasource.DataSourceService;
import io.staffos.datasource.DataSourceType;
import io.staffos.modeling.AutoModeler;
import io.staffos.modeling.AutoModeler.Adoption;
import io.staffos.modeling.ModelingService;
import io.staffos.query.QueryService;
import io.staffos.query.demo.DemoModel;
import io.staffos.query.protocol.SemanticQuery;
import io.staffos.query.protocol.TimeSpec;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.context.TestPropertySource;
import tools.jackson.databind.json.JsonMapper;

@TestPropertySource(
        properties =
                "spring.datasource.url=jdbc:h2:mem:p2Model;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH;DB_CLOSE_DELAY=-1")
class AutoModelApiTest extends ApiTestSupport {
    @Autowired ModelingService service;
    @Autowired DataSourceService sources;
    @Autowired JsonMapper mapper;
    @Autowired QueryService queries;

    @Test
    void administrativeScopeAndEvidence() throws Exception {
        var r =
                service.create(
                        "t1",
                        "sam",
                        new ModelingService.CreateRequest(
                                "p2_check", "流量分析", null, "trade", "warehouse", "fct_traffic_di"));
        String uri = "/api/v1/datasets/p2_check/model-suggestions";
        String data = mapper.writeValueAsString(r.draft());
        String sam = token("sam");
        mvc.perform(json(post(uri + "?version=0"), token("alice"), data))
                .andExpect(status().isForbidden());
        mvc.perform(json(post(uri + "?version=1"), sam, data)).andExpect(status().isConflict());
        var raw = body(json(post(uri + "?version=0"), sam, data));
        assertThat(raw).doesNotContain("直播", "最近访客手机号");
        var plan = mapper.readValue(raw, AutoModeler.Advice.class);
        assertThat(plan.relations())
                .anyMatch(x -> x.table().equals("dim_region") && x.status().equals("READY"));
        var blocked =
                plan.relations().stream()
                        .filter(x -> x.status().equals("BLOCKED"))
                        .findFirst()
                        .orElseThrow();
        var wrong = new Adoption(0, r.draft(), plan.signature(), List.of("join:" + blocked.id()));
        mvc.perform(json(post(uri + "/apply"), sam, mapper.writeValueAsString(wrong)))
                .andExpect(status().isBadRequest());
        var forged = new Adoption(0, r.draft(), "forged", List.of("grain"));
        mvc.perform(json(post(uri + "/apply"), sam, mapper.writeValueAsString(forged)))
                .andExpect(status().isConflict());
        mvc.perform(
                        json(
                                post(uri + "/apply"),
                                sam,
                                mapper.writeValueAsString(
                                        new Adoption(
                                                0, r.draft(), plan.signature(), List.of("grain")))))
                .andExpect(status().isOk());
        assertThat(service.get("t1", "p2_check").draft()).isEqualTo(r.draft());
        assertThat(body(as(get("/api/v1/datasets/p2_check"), sam))).doesNotContain("dim_region");
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "BI_P2_PG_PORT", matches = "[0-9]{4,5}")
    void postgresPhysicalCatalogWithRealCompositeKey() {
        var port = Integer.parseInt(System.getenv("BI_P2_PG_PORT"));
        var pool =
                new DriverManagerDataSource(
                        "jdbc:postgresql://127.0.0.1:" + port + "/p2_model_eval",
                        "p2_eval",
                        System.getenv("BI_P2_PG_PASSWORD"));
        sources.registerBuiltIn(
                new DataSourceService.BuiltIn(
                        "p2pg", "业务表验收", "", DataSourceType.POSTGRESQL, pool));
        sources.sync("*", "p2pg");
        var scope = DemoModel.admin("ada");
        var r =
                service.create(
                        "t1",
                        "ada",
                        new ModelingService.CreateRequest(
                                "p2_order", "订单行", null, "trade", "p2pg", "fct_line"));
        var auto = service.automatic(scope, r.key(), r.draft(), 0);
        var plan = auto.preview(scope, 0);
        var owner =
                plan.relations().stream()
                        .filter(x -> x.table().equals("dim_shop"))
                        .findFirst()
                        .orElseThrow();
        assertThat(owner.status()).as(owner.toString()).isEqualTo("READY");
        assertThat(owner.basis()).isEqualTo("数据库外键");
        assertThat(owner.keys()).hasSize(2);
        assertThat(owner.matched()).isEqualTo(3);
        assertThat(plan.relations())
                .anyMatch(x -> x.table().equals("dim_zone") && x.reason().contains("不唯一"));
        var metric = plan.metrics().getFirst();
        var d =
                auto.apply(
                        scope,
                        new Adoption(
                                0,
                                r.draft(),
                                plan.signature(),
                                List.of("grain", "metric:" + metric.key(), "join:" + owner.id())));
        var saved = service.save("t1", "ada", r.key(), d, 0);
        service.publish("t1", "ada", r.key(), saved.version());
        var query =
                new SemanticQuery(
                        "semq/v1",
                        null,
                        List.of(SemanticQuery.MetricRef.of(metric.key())),
                        List.of(),
                        List.of(SemanticQuery.DimensionRef.of("shop_name")),
                        null,
                        null,
                        new TimeSpec(
                                null,
                                null,
                                TimeSpec.TimeRange.relative("last_week", null),
                                List.of(),
                                null,
                                null),
                        List.of(),
                        100,
                        null);
        var result = queries.execute(query, scope);
        assertThat(result.rows()).hasSize(2);
        assertThat(
                        result.rows().stream()
                                .mapToLong(row -> ((Number) row.get(metric.key())).longValue())
                                .sum())
                .isEqualTo(180);
    }
}
