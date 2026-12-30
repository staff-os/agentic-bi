package io.staffos.app;

import static org.assertj.core.api.Assertions.assertThat;

import com.sun.net.httpserver.HttpServer;
import io.staffos.app.config.ModelCatalog;
import io.staffos.app.intelligence.DatabasePlans;
import io.staffos.app.intelligence.ModelingPlan;
import io.staffos.app.intelligence.ModelingPlan.State;
import io.staffos.datasource.DataSourceService;
import io.staffos.datasource.DataSourceType;
import io.staffos.modeling.ModelingService;
import io.staffos.query.demo.DemoModel;
import java.net.InetSocketAddress;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.context.TestPropertySource;
import tools.jackson.databind.json.JsonMapper;

@TestPropertySource(
        properties = {
            "BI_MODELING_INFERENCE=ACTIVE",
            "spring.datasource.url=jdbc:h2:mem:semanticModeling;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH"
        })
class SemanticModelingApiTest extends IsolatedApiTestSupport {
    @Autowired io.staffos.governance.security.LocalAccountStore accounts;
    @Autowired io.staffos.common.ScopeResolver resolver;
    @Autowired DatabasePlans plans;

    private io.staffos.common.Scope actor() {
        return resolver.resolve(accounts.findByUsername("t1", "sam").orElseThrow().scope());
    }

    @Autowired ModelCatalog models;
    @Autowired DataSourceService sources;
    @Autowired ModelingService modeling;
    @Autowired JsonMapper mapper;

    @Test
    void normalWorkerPersistsReviewWithoutSendingAnswersOrReinvokingModel() throws Exception {
        var db =
                new DriverManagerDataSource(
                        "jdbc:h2:mem:semanticWh;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
                        "sa",
                        "");
        var sql = new JdbcTemplate(db);
        sql.execute(
                "CREATE TABLE capture_log(log_id INT PRIMARY KEY, dt DATE, rig_fee DECIMAL(14,2),"
                        + " email VARCHAR)");
        sql.execute("COMMENT ON COLUMN capture_log.rig_fee IS '机位费用（元）'");
        sql.execute("INSERT INTO capture_log VALUES(1,CURRENT_DATE,18.2,'private-value')");
        sources.registerBuiltIn(
                new DataSourceService.BuiltIn("semanticwh", "采集记录", "", DataSourceType.H2, db));
        sources.test("*", "semanticwh");
        sources.sync("*", "semanticwh");
        var requests = new CopyOnWriteArrayList<String>();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext(
                "/v1/chat/completions",
                exchange -> {
                    try (exchange) {
                        var input = mapper.readTree(exchange.getRequestBody());
                        String content = input.at("/messages/1/content").asString();
                        requests.add(content);
                        String result =
                                content.startsWith("[") ? "[[1,\"MEASURE\",[\"机台使用费\"]]]" : "[1]";
                        var reply =
                                mapper.writeValueAsBytes(
                                        Map.of(
                                                "choices",
                                                List.of(
                                                        Map.of(
                                                                "message",
                                                                Map.of("content", result))),
                                                "usage",
                                                Map.of("total_tokens", 20)));
                        exchange.sendResponseHeaders(200, reply.length);
                        exchange.getResponseBody().write(reply);
                    }
                });
        var admin = DemoModel.admin("ada");
        var actor = actor();
        server.start();
        try {
            models.upsert(
                    admin,
                    "",
                    0,
                    new ModelCatalog.ModelDraft(
                            "本地术语",
                            "Custom",
                            "http://127.0.0.1:" + server.getAddress().getPort() + "/v1",
                            "local",
                            5,
                            true,
                            "test-credential",
                            false));
            var model = models.overview(admin).models().getFirst();
            models.route(admin, 1, new ModelCatalog.ModelRouting(model.id(), "rules", "rules"));
            var revision = plans.catalog(actor, "semanticwh").revision();
            var submitted =
                    plans.start(
                            actor,
                            new ModelingPlan.StartPlan(
                                    "infer_job",
                                    "semanticwh",
                                    "trade",
                                    revision,
                                    List.of(),
                                    false,
                                    List.of("not-a-model-input"),
                                    List.of(),
                                    60));
            var ready = await(submitted.id(), State.READY);
            var candidate = ready.candidates().getFirst();
            assertThat(candidate.terms().toString())
                    .as("%s %s", requests, candidate)
                    .contains("机台使用费", "模型建议");
            assertThat(requests).hasSize(2);
            assertThat(requests.toString())
                    .doesNotContain(
                            "email",
                            "private-value",
                            "capture_log",
                            "not-a-model-input",
                            "test-credential");
            assertThat(models.overview(admin).models().getFirst().usage().calls()).isEqualTo(2);
            plans.apply(
                    actor,
                    ready.id(),
                    new ModelingPlan.ApplyPlan(ready.signature(), List.of(candidate.key())));
            await(ready.id(), State.COMPLETED);
            assertThat(requests).hasSize(2);
            assertThat(modeling.get(actor.tenant(), candidate.key()).draft().metrics())
                    .anyMatch(m -> m.synonyms().contains("机台使用费"));
        } finally {
            server.stop(0);
        }
    }

    private ModelingPlan await(String id, State expected) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
        ModelingPlan row;
        do {
            row = plans.get(actor(), id);
            if (!Set.of(State.QUEUED, State.RUNNING, State.APPLYING).contains(row.state())) {
                break;
            }
            Thread.sleep(60);
        } while (System.nanoTime() < deadline);
        assertThat(row.state()).as("%s %s", row.message(), row.results()).isEqualTo(expected);
        return row;
    }
}
