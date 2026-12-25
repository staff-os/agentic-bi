package io.staffos.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.staffos.agent.AgentService;
import io.staffos.agent.event.SessionEventStore;
import io.staffos.agent.nlq.Turn;
import io.staffos.app.intelligence.HintGovernance;
import io.staffos.app.intelligence.HintGovernance.DraftRequest;
import io.staffos.app.intelligence.HintGovernance.Edit;
import io.staffos.app.intelligence.HintGovernance.HintReviewRequest;
import io.staffos.app.intelligence.HintGovernance.RestoreRequest;
import io.staffos.app.intelligence.HintStore;
import io.staffos.app.intelligence.HintStore.HintReplay;
import io.staffos.app.intelligence.HintStore.Proposal;
import io.staffos.app.store.SharedSemantics;
import io.staffos.common.BiException;
import io.staffos.common.Scope;
import io.staffos.query.demo.DemoModel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@TestPropertySource(
        properties = {
            "spring.datasource.url=jdbc:h2:mem:hintGovernance;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH;DB_CLOSE_DELAY=-1",
            "bi.hints.mode=ACTIVE",
            "BI_PGVECTOR_ENABLED=false",
            "BI_NEO4J_URL="
        })
class HintGovernanceApiTest extends ApiTestSupport {
    static final String ROOT = "/api/v1/semantic/hint-";
    static final String PATH = ROOT + "proposals";
    @Autowired HintGovernance governance;
    @Autowired HintStore store;
    @Autowired JsonMapper mapper;
    @Autowired AgentService agent;
    @Autowired SessionEventStore events;
    @Autowired JdbcClient jdbc;
    @Autowired TransactionTemplate tx;
    @Autowired SharedSemantics semantics;

    private static Scope actor(String tenant, boolean admin) {
        var who = admin ? DemoModel.admin("ada") : DemoModel.steward("sam");
        return new Scope(
                tenant, "w1", who.userId(), who.roles(), who.attributes(), who.clearance());
    }

    private static Edit concept(String id, String phrase) {
        return new Edit(
                id,
                "仓储结余",
                "stock_qty",
                "每日最后一次盘点的实物件数",
                "仓储部盘点规范",
                List.of(phrase),
                List.of("上周各大区" + phrase),
                List.of("上周" + phrase + "金额"),
                true);
    }

    private static HintReviewRequest review(Proposal p) {
        return new HintReviewRequest(p.generation(), p.runId(), "复核通过", true);
    }

    private Proposal ready(Scope who, String request, Edit edit) {
        var base = governance.workspace(who).version();
        var p = governance.save(who, null, new DraftRequest(request, base, 0, edit));
        var run = governance.evaluate(who, p.id(), 1);
        assertThat(run.passed()).as(run.samples().toString()).isTrue();
        return governance.detail(who, p.id());
    }

    @Test
    void httpReviewAndConflicts() throws Exception {
        String sam = token("sam");
        String ada = token("ada");
        mvc.perform(as(get(PATH), token("alice"))).andExpect(status().isForbidden());
        var draft = new DraftRequest("case-0001", 0, 0, concept("", "压仓量"));
        String data = mapper.writeValueAsString(draft);
        var p = mapper.readValue(body(json(post(PATH), sam, data)), Proposal.class);
        assertThat(mapper.readValue(body(json(post(PATH), sam, data)), Proposal.class).id())
                .isEqualTo(p.id());
        String path = PATH + "/" + p.id();
        var run =
                mapper.readValue(
                        body(as(post(path + "/evaluate?generation=1"), sam)), HintReplay.class);
        assertThat(run.passed()).as(run.samples().toString()).isTrue();
        assertThat(run.after()).isGreaterThan(run.before());
        assertThat(store.current("t1")).isEmpty();
        var request = mapper.writeValueAsString(new HintReviewRequest(2, run.id(), "复核通过", false));
        mvc.perform(json(post(path + "/publish"), sam, request)).andExpect(status().isForbidden());
        mvc.perform(json(post(path + "/publish"), ada, request.replace(run.id(), "forged")))
                .andExpect(status().isConflict());
        mvc.perform(as(get(ROOT + "runs/" + run.id()), ada)).andExpect(status().isOk());
        mvc.perform(json(post(path + "/publish"), ada, request)).andExpect(status().isOk());
        mvc.perform(json(post(path + "/publish"), ada, request)).andExpect(status().isConflict());
        assertThat(new HintStore(jdbc, tx, mapper, semantics).current("t1")).hasSize(1);
        var other = actor("t-other", true);
        assertThatThrownBy(() -> governance.detail(other, p.id())).isInstanceOf(BiException.class);
        assertThatThrownBy(() -> governance.run(other, run.id())).isInstanceOf(BiException.class);
        assertThat(store.current("t-other")).isEmpty();
        var restore = new RestoreRequest("restore-000", 1);
        var back =
                mapper.readValue(
                        body(
                                json(
                                        post(ROOT + "releases/0/restore"),
                                        ada,
                                        mapper.writeValueAsString(restore))),
                        Proposal.class);
        assertThat(store.current("t1")).hasSize(1);
        var rollback = governance.evaluate(actor("t1", true), back.id(), 1);
        assertThat(rollback.regressions()).isPositive();
        var noAck = mapper.writeValueAsString(new HintReviewRequest(2, rollback.id(), "", false));
        mvc.perform(json(post(PATH + "/" + back.id() + "/publish"), sam, noAck))
                .andExpect(status().isBadRequest());
        mvc.perform(
                        json(
                                post(PATH + "/" + back.id() + "/publish"),
                                sam,
                                noAck.replace("false", "true")))
                .andExpect(status().isOk());
        assertThat(store.current("t1")).isEmpty();
        assertThat(governance.workspace(actor("t1", true)).version()).isEqualTo(2);
        assertThat(governance.version(actor("t1", false), 1).book().concepts()).hasSize(1);
    }

    @Test
    void blockingEditAndRejectionInvalidateTheOldRun() {
        Scope sam = actor("t-block", false);
        Scope ada = actor("t-block", true);
        var bad =
                new Edit(
                        "",
                        "仓储结余",
                        "stock_qty",
                        "说明",
                        "依据",
                        List.of("压仓量"),
                        List.of("上周压仓量"),
                        List.of("昨天压仓量"),
                        true);
        var p = governance.save(sam, null, new DraftRequest("block-001", 0, 0, bad));
        var run = governance.evaluate(sam, p.id(), 1);
        assertThat(run.passed()).isFalse();
        assertThat(governance.evaluate(sam, p.id(), 1).id()).isEqualTo(run.id());
        var old = governance.detail(sam, p.id());
        assertThatThrownBy(() -> governance.review(ada, p.id(), review(old), true))
                .isInstanceOf(BiException.class);
        var fixed =
                governance.save(
                        sam, p.id(), new DraftRequest("", 0, 2, concept(p.change(), "压仓量")));
        assertThat(fixed.runId()).isEmpty();
        assertThatThrownBy(() -> governance.evaluate(sam, p.id(), 2))
                .isInstanceOf(BiException.class);
        assertThat(governance.evaluate(sam, p.id(), 3).passed()).isTrue();
        var current = governance.detail(sam, p.id());
        assertThatThrownBy(() -> governance.review(ada, p.id(), review(old), true))
                .isInstanceOf(BiException.class);
        governance.review(ada, p.id(), review(current), false);
        assertThatThrownBy(() -> governance.review(ada, p.id(), review(current), true))
                .isInstanceOf(BiException.class);
        assertThat(store.current("t-block")).isEmpty();
    }

    @Test
    void stalePolicyCannotPublish() {
        Scope sam = actor("t-policy", false);
        var p = ready(sam, "policy-001", concept("", "压仓量"));
        jdbc.sql("INSERT INTO perm_revision(tenant,revision) VALUES('t-policy',1)").update();
        assertThatThrownBy(
                        () -> governance.review(actor("t-policy", true), p.id(), review(p), true))
                .isInstanceOf(BiException.class);
        assertThat(store.current("t-policy")).isEmpty();
    }

    @Test
    void concurrentReleasesHaveOneWinner() throws Exception {
        Scope sam = actor("t-race", false);
        Scope ada = actor("t-race", true);
        var a = ready(sam, "race-0001", concept("", "压仓量"));
        var b = ready(sam, "race-0002", concept("", "尾仓量"));
        try (var pool = Executors.newFixedThreadPool(2)) {
            var attempts =
                    List.of(a, b).stream()
                            .map(p ->
                                    pool.submit(() -> {
                                        try {
                                            governance.review(ada, p.id(), review(p), true);
                                            return true;
                                        } catch (BiException ex) {
                                            assertThat(ex.code().httpStatus()).isEqualTo(409);
                                            return false;
                                        }
                                    }))
                            .toList();
            assertThat(List.of(attempts.getFirst().get(), attempts.getLast().get()))
                    .containsExactlyInAnyOrder(true, false);
        }
        assertThat(governance.workspace(sam).version()).isEqualTo(1);
    }

    @Test
    void disabledConceptCanBeRestoredAndExamplesAreProtected() {
        var sam = actor("t-disable", false);
        var ada = actor("t-disable", true);
        var first = ready(sam, "initial-01", concept("", "压仓量"));
        governance.review(ada, first.id(), review(first), true);
        var scoped =
                new Scope(
                        "t-disable",
                        "w1",
                        "limited",
                        java.util.Set.of(Scope.DATA_STEWARD),
                        java.util.Map.of(),
                        2);
        assertThat(governance.workspace(scoped).active().concepts()).isEmpty();
        assertThatThrownBy(() -> governance.run(scoped, first.runId()))
                .isInstanceOf(BiException.class);
        var stop =
                new Edit(
                        first.change(),
                        "仓储结余",
                        "stock_qty",
                        "盘点件数",
                        "仓储规范",
                        List.of("压仓量"),
                        List.of("上周各大区压仓量"),
                        List.of("上周压仓量金额"),
                        false);
        var off = ready(sam, "disable-01", stop);
        governance.review(ada, off.id(), review(off), true);
        assertThat(store.current("t-disable")).isEmpty();
        var on = ready(sam, "enable-001", concept(first.change(), "压仓量"));
        governance.review(ada, on.id(), review(on), true);
        assertThat(store.current("t-disable")).hasSize(1);
        assertThat(governance.version(ada, 2).book().concepts().getFirst().enabled()).isFalse();
    }

    @Test
    void rejectsUnrelatedExamplesAndOverlappingLabels() {
        var sam = actor("t-invalid", false);
        for (String example : List.of("上周库存", "上周压仓量金额", "上周压仓量13800000000")) {
            var edit =
                    new Edit(
                            "",
                            "仓储结余",
                            "stock_qty",
                            "盘点件数",
                            "仓储规范",
                            List.of("压仓量"),
                            List.of(example),
                            List.of("上周压仓量金额"),
                            true);
            assertThatThrownBy(() ->
                            governance.save(sam, null, new DraftRequest("invalid-01", 0, 0, edit)))
                    .isInstanceOf(BiException.class);
        }
        assertThat(governance.workspace(sam).proposals()).isEmpty();
    }

    private JsonNode reply(String id) {
        return mapper.valueToTree(
                events.after(id, 0).stream()
                        .filter(e -> List.of("answer", "clarification", "error").contains(e.type()))
                        .reduce((a, b) -> b)
                        .orElseThrow()
                        .payload());
    }

    private boolean completes(Scope scope, String phrase, String day, String range, String area) {
        String question = day + area + phrase;
        String session = agent.createSession(scope, question).id();
        var ask = new AgentService.Ask(false, null, List.of(), "rules");
        agent.ask(session, question, scope, ask);
        var first = reply(session);
        for (var option : first.path("options")) {
            if (!option.path("label").asString("").equals("期末库存")) {
                continue;
            }
            var choice =
                    new Turn.Choice(
                            first.path("kind").asString(),
                            first.path("text").asString(),
                            option.path("value").asString(),
                            option.path("label").asString());
            agent.ask(
                    session,
                    question,
                    scope,
                    new AgentService.Ask(false, choice, List.of(), "rules"));
            var after = reply(session).path("query");
            return after.path("metrics").path(0).path("metric").asString("").equals("stock_qty")
                    && after.path("filters").toString().contains(area)
                    && after.path("time").toString().contains(range);
        }
        return false;
    }

    @Test
    void measureTwoRoundsAndRestoreOnSeparateQuestions() throws Exception {
        Scope sam = actor("t-study", false);
        Scope ada = actor("t-study", true);
        var words = List.of("压仓量", "尾仓量");
        List<String> results = new ArrayList<>();
        var detail = new ArrayList<String>();
        detail.add("# 两轮治理与回滚验证");
        detail.add("");
        detail.add("版本 | 实际问法 | 目标、日期和区域均正确 | 反例未推荐库存件数");
        detail.add("---|---|---|---");
        var periods = List.of(List.of("昨天", "yesterday"), List.of("上月", "last_month"));
        for (int i = 0; i <= 3; i++) {
            int total = 0;
            int safe = 0;
            for (String word : words) {
                for (var period : periods) {
                    for (String area : List.of("华东", "华南", "华北")) {
                        boolean pass =
                                completes(sam, word, period.getFirst(), period.getLast(), area);
                        String q = period.getFirst() + area + word;
                        String counter = agent.createSession(sam, q + "金额").id();
                        agent.ask(
                                counter,
                                q + "金额",
                                sam,
                                new AgentService.Ask(false, null, List.of(), "rules"));
                        var result = reply(counter);
                        boolean ok =
                                result.has("options")
                                        && !result.path("options").toString().contains("期末库存");
                        if (pass) {
                            total++;
                        }
                        if (ok) {
                            safe++;
                        }
                        if (i == 1 || i == 3) {
                            assertThat(pass).as(q).isEqualTo(word.equals(words.getFirst()));
                        }
                        detail.add("v" + i + " | " + q + " | " + pass + " | " + ok);
                    }
                }
            }
            results.add("v" + i + " " + total + "/12 反例 " + safe + "/12");
            if (i == 2) {
                assertThat(safe).isEqualTo(12);
            }
            if (i == 3) {
                break;
            }
            Proposal p;
            if (i == 2) {
                p = governance.restore(sam, 1, new RestoreRequest("back-0001", 2));
                governance.evaluate(sam, p.id(), 1);
                p = governance.detail(sam, p.id());
            } else {
                var edit = concept("", "压仓量");
                if (i == 1) {
                    var key = governance.workspace(sam).active().concepts().getFirst().id();
                    edit =
                            new Edit(
                                    key,
                                    "仓储结余",
                                    "stock_qty",
                                    "每日最后一次盘点的实物件数",
                                    "仓储部盘点规范",
                                    words,
                                    List.of("上周各大区压仓量", "上周各大区尾仓量"),
                                    List.of("上周压仓量金额", "上周尾仓量金额"),
                                    true);
                }
                p = ready(sam, "study-000" + i, edit);
            }
            governance.review(ada, p.id(), review(p), true);
        }
        Files.write(
                Files.createDirectories(Path.of("target", "question-eval"))
                        .resolve("governance.txt"),
                results);
        Files.write(Path.of("target", "question-eval", "governance.md"), detail);
        assertThat(results.stream().map(line -> line.split(" ")[1]))
                .containsExactly("0/12", "6/12", "12/12", "6/12");
        assertThat(results.get(1).substring(2)).isEqualTo(results.get(3).substring(2));
    }
}
