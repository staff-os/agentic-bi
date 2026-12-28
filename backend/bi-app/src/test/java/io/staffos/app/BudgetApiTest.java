package io.staffos.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import com.sun.net.httpserver.HttpServer;
import io.staffos.agent.nlq.ModelCallTrace.Blocked;
import io.staffos.agent.nlq.ParseOutcome;
import io.staffos.agent.nlq.QuestionParser;
import io.staffos.app.config.ModelCatalog;
import io.staffos.app.diagnostics.ModelBudget;
import io.staffos.app.diagnostics.ModelMeter;
import io.staffos.common.Scope;
import io.staffos.semantic.service.SemanticRepository;
import java.net.InetSocketAddress;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import tools.jackson.databind.json.JsonMapper;

@TestPropertySource(
        properties =
                "spring.datasource.url=jdbc:h2:mem:budget;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH")
class BudgetApiTest extends IsolatedApiTestSupport {
    private static final String BUDGET = "/api/v1/diagnostics/budget";
    private static final String MODELS = "/api/v1/models";
    private final Scope tenant = new Scope("t1", "w1", "ada", Set.of("admin"), Map.of(), 3);
    @Autowired JsonMapper json;
    @Autowired QuestionParser parser;
    @Autowired SemanticRepository semantics;
    @Autowired ModelBudget budget;
    @Autowired JdbcClient db;
    @Autowired PlatformTransactionManager manager;

    private String policy(long rev, boolean allow, String amount) {
        return q(
                "{'revision':"
                        + rev
                        + ",'monthlyLimit':"
                        + amount
                        + ",'enabled':true,'warnPercent':80,'inputLimit':65536,'outputLimit':500,'allowRules':"
                        + allow
                        + "}");
    }

    private ParseOutcome parse() {
        return parser.parse("上周GMV", semantics.current(tenant), tenant);
    }

    @Test
    void chargesRealCallsHoldsAcrossWorkersAndNeverGuesses() throws Exception {
        String admin = token("ada");
        String analyst = token("alice");
        var other = new Scope("t2", "w1", "ada", Set.of("admin"), Map.of(), 3);
        String tight = policy(0, false, "0.066036");
        mvc.perform(as(get(BUDGET), analyst)).andExpect(status().isForbidden());
        mvc.perform(json(put(BUDGET), analyst, tight)).andExpect(status().isForbidden());
        mvc.perform(json(put(BUDGET), admin, policy(0, false, "-1")))
                .andExpect(status().isBadRequest());
        assertThat(budget.current(tenant).status()).isEqualTo("OFF");
        mvc.perform(json(put(BUDGET), admin, tight)).andExpect(status().isOk());
        mvc.perform(json(put(BUDGET), admin, tight)).andExpect(status().isConflict());
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var sent = new AtomicInteger();
        var cap = new AtomicInteger();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext(
                "/v1/chat/completions",
                exchange -> {
                    try (exchange) {
                        cap.set(
                                json.readTree(exchange.getRequestBody().readAllBytes())
                                        .path("max_tokens")
                                        .asInt(0));
                        int n = sent.incrementAndGet();
                        if (n == 1) {
                            entered.countDown();
                            try {
                                release.await(20, TimeUnit.SECONDS);
                            } catch (InterruptedException ex) {
                                Thread.currentThread().interrupt();
                            }
                        }
                        var content =
                                q(
                                        "{'version':'semq/v1','metrics':['gmv'],'time':{'range':'last_week'}}");
                        var usage =
                                n == 1
                                        ? Map.of(
                                                "prompt_tokens",
                                                20,
                                                "completion_tokens",
                                                10,
                                                "total_tokens",
                                                30)
                                        : Map.of("total_tokens", 30);
                        var data =
                                json.writeValueAsBytes(
                                        Map.of(
                                                "choices",
                                                List.of(
                                                        Map.of(
                                                                "message",
                                                                Map.of("content", content))),
                                                "usage",
                                                usage));
                        exchange.sendResponseHeaders(200, data.length);
                        exchange.getResponseBody().write(data);
                    }
                });
        server.start();
        try (var worker = Executors.newVirtualThreadPerTaskExecutor()) {
            String url = "http://127.0.0.1:" + server.getAddress().getPort() + "/v1";
            String draft =
                    json.writeValueAsString(
                            new ModelCatalog.ModelDraft(
                                    "预算回环", "Custom", url, "meter", 30, true, "test-only", false));
            String saved = body(json(post(MODELS + "?revision=0"), admin, draft));
            String id = JsonPath.read(saved, "$.models[0].id");
            String key =
                    JsonPath.read(
                            body(as(get("/api/v1/diagnostics/models"), admin)),
                            "$.versions[0].versionKey");
            body(
                    json(
                            put(MODELS + "/routing?revision=1"),
                            admin,
                            json.writeValueAsString(
                                    new ModelCatalog.ModelRouting(id, id, "rules"))));
            assertThatThrownBy(this::parse).isInstanceOf(Blocked.class);
            assertThat(sent).hasValue(0);
            assertThat(budget.current(tenant).lastBlock()).isEqualTo("NO_PRICE");
            mvc.perform(
                            json(
                                    put("/api/v1/diagnostics/models/prices"),
                                    admin,
                                    json.writeValueAsString(
                                            Map.of(
                                                    "versionKey",
                                                    key,
                                                    "revision",
                                                    0,
                                                    "inputRate",
                                                    1,
                                                    "outputRate",
                                                    1))))
                    .andExpect(status().isOk());
            var first = worker.submit(this::parse);
            try {
                assertThat(entered.await(10, TimeUnit.SECONDS)).isTrue();
                var second = new ModelBudget(db, manager);
                assertThat(second.current(tenant).inFlight()).isOne();
                assertThat(second.current(tenant).status()).isEqualTo("EXHAUSTED");
                var target = new ModelMeter.Target("t1", ModelMeter.Origin.TENANT, key);
                var tasks =
                        java.util.stream.IntStream.range(0, 10)
                                .mapToObj(i ->
                                        worker.submit(() -> {
                                            assertThatThrownBy(() ->
                                                            second.reserve(
                                                                    target,
                                                                    ModelMeter.Purpose.QUERY,
                                                                    128))
                                                    .isInstanceOf(Blocked.class);
                                        }))
                                .toList();
                for (var t : tasks) {
                    t.get(5, TimeUnit.SECONDS);
                }
                assertThat(second.current(tenant).blocked()).isEqualTo(11);
                assertThat(second.current(other).status()).isEqualTo("OFF");
                assertThat(
                                second.reserve(
                                        ModelMeter.Target.probe("t2", ModelMeter.Origin.TENANT),
                                        ModelMeter.Purpose.QUERY,
                                        128))
                        .isNull();
            } finally {
                release.countDown();
            }
            assertThat(first.get(10, TimeUnit.SECONDS)).isInstanceOf(ParseOutcome.Understood.class);
            assertThat(cap).hasValue(500);
            assertThat(budget.current(tenant).spent()).isEqualByComparingTo("0.00003");
            assertThat(budget.current(tenant).reserved()).isZero();
            assertThatThrownBy(this::parse).isInstanceOf(Blocked.class);
            mvc.perform(json(put(BUDGET), admin, policy(1, true, "0.000035")))
                    .andExpect(status().isOk());
            assertThat(budget.current(tenant).status()).isEqualTo("WARNING");
            assertThat(((ParseOutcome.Understood) parse()).engine()).contains("预算保护");
            assertThat(sent).hasValue(1);
            mvc.perform(json(put(BUDGET), admin, policy(2, false, "10")))
                    .andExpect(status().isOk());
            parse();
            assertThat(budget.current(tenant).status()).isEqualTo("UNCERTAIN");
            assertThat(budget.current(tenant).reserved()).isEqualByComparingTo("0.066036");
            assertThatThrownBy(this::parse).isInstanceOf(Blocked.class);
            assertThat(sent).hasValue(2);
            assertThat(body(as(get(BUDGET), admin)))
                    .doesNotContain(url, key, "meter", "GMV", "test-only");
        } finally {
            release.countDown();
            server.stop(0);
        }
    }
}
