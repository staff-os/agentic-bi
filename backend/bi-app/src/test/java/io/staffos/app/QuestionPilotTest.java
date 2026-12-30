package io.staffos.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.staffos.agent.AgentService;
import io.staffos.agent.event.SessionEventStore;
import io.staffos.agent.nlq.MultilingualQueries.Mode;
import io.staffos.app.intelligence.QueryPilots;
import io.staffos.common.Scope;
import io.staffos.query.demo.DemoModel;
import io.staffos.query.protocol.SemanticQuery;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;
import tools.jackson.databind.json.JsonMapper;

@TestPropertySource(
        properties =
                "spring.datasource.url=jdbc:h2:mem:questionPilots;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH")
class QuestionPilotTest extends IsolatedApiTestSupport {
    private static final String ROOT = "/api/v1/ontology";
    private static final String PREPARE = ROOT + "/explore/interpret";
    private static final String EXECUTE = ROOT + "/explore/execute";
    private static final String PILOTS = ROOT + "/explore/pilots";
    @Autowired AgentService agent;
    @Autowired SessionEventStore events;
    @Autowired QueryPilots registry;
    @Autowired JsonMapper mapper;

    private String change(Mode mode, boolean multi, boolean history) {
        return mapper.writeValueAsString(
                new QueryPilots.PilotSettings(
                        registry.current("t1").revision(), mode, multi, history));
    }

    private void configure(Mode mode, boolean multi, boolean history) throws Exception {
        mvc.perform(json(put(PILOTS), token("ada"), change(mode, multi, history)))
                .andExpect(status().isOk());
    }

    private List<String> reply(Scope actor, String text) {
        var session = agent.createSession(actor, "按当前租户模式核验");
        agent.ask(session.id(), text, actor);
        return events.after(session.id(), 0).stream()
                .map(e ->
                        e.type()
                                + ":"
                                + e.payload().getOrDefault("text", "")
                                + ":"
                                + e.payload().getOrDefault("question", ""))
                .toList();
    }

    @Test
    void onlyAdminCanChangeModesAndShadowKeepsReply() throws Exception {
        String old = change(Mode.OFF, false, false);
        mvc.perform(json(put(PILOTS), token("sam"), old)).andExpect(status().isForbidden());
        mvc.perform(json(put(PILOTS), token("ada"), old)).andExpect(status().isOk());
        mvc.perform(json(put(PILOTS), token("ada"), old)).andExpect(status().isConflict());
        String text = "GMV by area last month";
        var actor = DemoModel.steward("sam");
        var before = reply(actor, text);
        configure(Mode.SHADOW, false, false);
        assertThat(reply(actor, text)).isEqualTo(before);
        configure(Mode.ACTIVE, false, false);
        assertThat(registry.current("other").language()).isEqualTo(Mode.OFF);
        var session = agent.createSession(actor, "跨语言连续问数");
        agent.ask(session.id(), text, actor);
        agent.ask(session.id(), "what about last week?", actor);
        var log = events.after(session.id(), 0);
        assertThat(log.stream().filter(e -> "turn_done".equals(e.type()))).hasSize(2);
        var answers = log.stream().filter(e -> "answer".equals(e.type())).toList();
        assertThat(answers).as("%s", log.stream().map(e -> e.type()).toList()).hasSize(2);
        var parser = new io.staffos.query.protocol.QueryParser();
        var a = parser.parse(mapper.writeValueAsString(answers.getFirst().payload().get("query")));
        var b = parser.parse(mapper.writeValueAsString(answers.getLast().payload().get("query")));
        assertThat(a.dimensions()).containsExactly(SemanticQuery.DimensionRef.of("area"));
        assertThat(a.metrics()).isEqualTo(b.metrics());
        assertThat(a.dimensions()).isEqualTo(b.dimensions());
        assertThat(a.time()).isNotEqualTo(b.time());
        assertThat(mapper.valueToTree(answers.getFirst().payload()).at("/result/rows").size())
                .isPositive();
        assertThat(reply(actor, "Explain GMV by area last month, do not run a query"))
                .noneMatch(e -> e.startsWith("answer:"));
        assertThat(reply(actor, "GMV last week except unbound condition"))
                .noneMatch(e -> e.startsWith("answer:"));
        configure(Mode.OFF, false, false);
        assertThat(reply(actor, text)).isEqualTo(before);
    }

    private void publish() throws Exception {
        String user = token("sam");
        String admin = token("ada");
        String definition =
                q(
                        """
                        {'definition':{'id':'','revision':0,'kind':'OBJECT','key':'pilot_day','label':'日交易','domain':'trade','stewardRef':'sam','dataset':'ds_trade',
                        'grain':'渠道省份日','identityFields':['province','channel','dt'],'metricRefs':['gmv']}}
                        """);
        String response =
                mvc.perform(json(post(ROOT + "/drafts"), user, definition))
                        .andExpect(status().isOk())
                        .andReturn()
                        .getResponse()
                        .getContentAsString();
        String id = mapper.readTree(response).path("id").asString();
        int rev = 0;
        for (String action : List.of("validate", "submit", "review", "publish")) {
            rev++;
            String input = q("{'expectedRev':" + rev + ",'approved':true}");
            mvc.perform(
                            json(
                                    post(ROOT + "/bundles/" + id + "/" + action),
                                    rev < 3 ? user : admin,
                                    input))
                    .andExpect(status().isOk());
        }
    }

    @Test
    void aggregateThresholdIsAppliedAfterGrouping() throws Exception {
        configure(Mode.ACTIVE, false, false);
        var actor = DemoModel.steward("sam");
        var session = agent.createSession(actor, "组合门槛");
        agent.ask(session.id(), "上月按渠道看GMV，合计大于100元的有哪些", actor);
        var answers =
                events.after(session.id(), 0).stream()
                        .filter(e -> "answer".equals(e.type()))
                        .toList();
        assertThat(answers).as("%s", events.after(session.id(), 0)).hasSize(1);
        var parsed =
                new io.staffos.query.protocol.QueryParser()
                        .parse(
                                mapper.writeValueAsString(
                                        answers.getFirst().payload().get("query")));
        assertThat(parsed.having()).isNotNull();
        assertThat(parsed.filters()).isNull();
        assertThat(parsed.dimensions()).containsExactly(SemanticQuery.DimensionRef.of("channel"));
        configure(Mode.OFF, false, false);
    }

    @Test
    void previewRequiresConfirmationAndRollBackInvalidatesOldTicket() throws Exception {
        publish();
        var actor = DemoModel.analyst("alice", "华东");
        var session = agent.createSession(actor, "对象问句").id();
        String user = token("alice");
        configure(Mode.ACTIVE, true, false);
        String input =
                mapper.writeValueAsString(
                        Map.of(
                                "session",
                                session,
                                "text",
                                "上周按渠道看GMV",
                                "datasets",
                                List.of("ds_trade")));
        var endpoint = post(PREPARE);
        String ticket = mapper.readTree(body(json(endpoint, user, input))).path("id").asString();
        assertThat(ticket).isNotBlank();
        var french =
                body(
                        json(
                                post(PREPARE),
                                user,
                                input.replace(
                                        "上周按渠道看GMV", "Afficher GMV par 渠道 la semaine dernière")));
        assertThat(french).contains("渠道", "GMV");
        mvc.perform(
                        json(
                                post(PREPARE),
                                user,
                                input.replace(
                                        "上周按渠道看GMV", "Afficher GMV par 渠道 hier sauf un secteur")))
                .andExpect(status().is4xxClientError());
        String interval = "2025年2月8日到2025年2月11日";
        for (String phrase : List.of(interval + "按渠道分组，同时看GMV", interval + "，每天的GMV合计是多少")) {
            assertThat(body(json(post(PREPARE), user, input.replace("上周按渠道看GMV", phrase))))
                    .contains("2025-02-08", "2025-02-11");
        }
        for (String phrase :
                List.of("2025年2月29日的GMV", interval + "排除周末的GMV", interval + "上月的GMV")) {
            mvc.perform(json(post(PREPARE), user, input.replace("上周按渠道看GMV", phrase)))
                    .andExpect(status().is4xxClientError());
        }
        assertThat(events.after(session, 0)).isEmpty();
        String exec =
                mapper.writeValueAsString(
                        Map.of("session", session, "id", ticket, "datasets", List.of("ds_trade")));
        configure(Mode.ACTIVE, false, false);
        mvc.perform(json(post(EXECUTE), user, exec)).andExpect(status().is4xxClientError());
        assertThat(events.after(session, 0)).isEmpty();
        configure(Mode.ACTIVE, true, false);
        mvc.perform(json(post(PREPARE), user, input.replace("上周按渠道看GMV", "上周按渠道看GMV并排除部分人")))
                .andExpect(status().is4xxClientError());
        var next = mapper.readTree(body(json(post(PREPARE), user, input))).path("id").asString();
        var accepted = exec.replace(ticket, next);
        mvc.perform(json(post(EXECUTE), user, accepted)).andExpect(status().isNoContent());
        mvc.perform(json(post(EXECUTE), user, accepted)).andExpect(status().isNotFound());
        assertThat(events.after(session, 0).stream().filter(e -> "answer".equals(e.type())))
                .hasSize(1);
        assertThat(body(as(get(PILOTS), user))).contains("multiFact", "language");
    }
}
