package io.staffos.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.staffos.modeling.AutoModeler.Adoption;
import io.staffos.modeling.ModelingService;
import io.staffos.query.demo.DemoModel;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;
import tools.jackson.databind.json.JsonMapper;

@TestPropertySource(
        properties =
                "spring.datasource.url=jdbc:h2:mem:relationApi;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH")
class RelationAuditApiTest extends IsolatedApiTestSupport {
    @Autowired ModelingService service;
    @Autowired JsonMapper mapper;

    @Test
    void fullReviewRequiresExplicitConsentAndCurrentVersion() throws Exception {
        var admin = token("ada");
        var steward = token("sam");
        var scope = DemoModel.admin("ada");
        var r =
                service.create(
                        "t1",
                        "ada",
                        new ModelingService.CreateRequest(
                                "review_flow",
                                "流量复验",
                                null,
                                "trade",
                                "warehouse",
                                "fct_traffic_di"));
        var auto = service.automatic(scope, r.key(), r.draft(), 0);
        var plan = auto.preview(scope, 0);
        var relation =
                plan.relations().stream()
                        .filter(j -> j.table().equals("dim_region"))
                        .findFirst()
                        .orElseThrow();
        var draft =
                auto.apply(
                        scope,
                        new Adoption(
                                0,
                                r.draft(),
                                plan.signature(),
                                List.of(
                                        "grain",
                                        "metric:" + plan.metrics().getFirst().key(),
                                        "join:" + relation.id())));
        var saved = service.save("t1", "ada", r.key(), draft, 0);
        String root = "/api/v1/datasets/" + r.key();
        String params = "?version=" + saved.version() + "&full=true";
        var limited = mapper.readTree(body(as(post(root + "/validate"), steward)));
        assertThat(limited.path("relationAudits").size()).isZero();
        mvc.perform(as(post(root + "/validate?full=true"), admin))
                .andExpect(status().isBadRequest());
        mvc.perform(
                        json(
                                post(root + "/validate" + params),
                                admin,
                                mapper.writeValueAsString(draft)))
                .andExpect(status().isBadRequest());
        for (var action : List.of("/validate", "/publish", "/relation-audit")) {
            mvc.perform(as(post(root + action + params), steward))
                    .andExpect(status().isForbidden());
            mvc.perform(as(post(root + action + "?full=true&version=0"), admin))
                    .andExpect(status().isConflict());
        }
        var full = mapper.readTree(body(as(post(root + "/validate" + params), admin)));
        assertThat(full.at("/relationAudits/0/status").asString()).isEqualTo("PASSED");
        assertThat(full.at("/relationAudits/0/totals/0/before").isString()).isTrue();
        var published = mapper.readTree(body(as(post(root + "/publish" + params), admin)));
        assertThat(published.at("/validation/relationAudits"))
                .isEqualTo(full.path("relationAudits"));
        mvc.perform(as(post(root + "/relation-audit" + params), admin))
                .andExpect(status().isConflict());
        var revision = published.at("/dataset/version").asLong();
        var checked =
                mapper.readTree(
                        body(as(post(root + "/relation-audit?version=" + revision), admin)));
        assertThat(checked.path(0).path("status").asString()).isEqualTo("PASSED");
        assertThat(checked.path(0).path("beforeRows").asLong()).isEqualTo(3360);
        assertThat(service.get("t1", r.key()).version()).isEqualTo(revision);
    }
}
