package io.staffos.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.staffos.agent.event.SessionEventStore;
import io.staffos.app.intelligence.BusinessTurnService;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/** 从冻结文件建立两份业务模型，完成独立审批与全量校验后，从对话入口按不同时间核验真实查询结果。 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@TestPropertySource(
        properties =
                "spring.datasource.url=jdbc:h2:mem:businessChat;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH")
class BusinessTurnApiTest extends IsolatedApiTestSupport {
    private static final String ROOT = "/api/v1/ontology";
    private static final String PILOTS = ROOT + "/explore/pilots";
    private static final String QUESTION = "2026-01-01 至 2026-02-28 按归属片区看回款金额";
    private static final String DAY = "2026-02-28";
    private static final String PROFILE =
            """
            {"namespace":"sales","timeRole":"回款日期","calendar":"natural","zone":"Asia/Shanghai","currency":"CNY"}
            """;
    @Autowired JsonMapper mapper;
    @Autowired BusinessTurnService business;
    private String steward;
    private String admin;
    private String user;
    private String area;

    private JsonNode call(MockHttpServletRequestBuilder request) throws Exception {
        var response = mvc.perform(request).andReturn().getResponse();
        String body = response.getContentAsString(StandardCharsets.UTF_8);
        assertThat(response.getStatus()).as("%s", body).isBetween(200, 299);
        return mapper.readTree(body);
    }

    private JsonNode waitUntil(String path, String who, Predicate<JsonNode> ready)
            throws Exception {
        var until = System.nanoTime() + Duration.ofSeconds(25).toNanos();
        JsonNode current;
        do {
            current = call(as(get(path), who));
            if (ready.test(current)) {
                return current;
            }
            Thread.sleep(50);
        } while (System.nanoTime() < until);
        throw new AssertionError("未等到预期状态：" + current);
    }

    private void publishDataset(String key, boolean receipts) throws Exception {
        var path = "/api/v1/datasets";
        String input =
                q("{'key':'%s','name':'%s','domain':'trade','dataSource':'receipt_rows','table':'uploaded_data'}")
                        .formatted(key, receipts ? "客户回款明细" : "客户归属历史");
        var draft = (ObjectNode) call(json(post(path), steward, input)).path("draft");
        draft.put("timeField", receipts ? "field_1" : "field_4");
        draft.put("grain", receipts ? "每笔回款" : "客户版本");
        if (receipts) {
            draft.putArray("metrics")
                    .add(
                            mapper.readTree(
                                    """
                                    {"key":"receipt_amount","name":"回款金额","aggregation":{"function":"SUM","field":"field_3"},
                                     "additivity":"ADDITIVE","unit":"万元","format":"number","polarity":"HIGHER_BETTER"}
                                    """));
        } else {
            area = draft.at("/fields/5/dimension").asString();
            assertThat(area).isNotBlank();
        }
        call(json(put(path + "/" + key + "?version=0"), steward, draft.toString()));
        call(as(post(path + "/" + key + "/publish?version=1"), steward));
    }

    private String draft(String asset) throws Exception {
        return call(json(post(ROOT + "/drafts"), steward, "{\"definition\":" + asset + "}"))
                .path("id")
                .asString();
    }

    private String publish(String key, String label, String fields) throws Exception {
        String id =
                draft(
                        """
                        {"id":"","revision":0,"kind":"OBJECT","key":"%s","label":"%s","domain":"trade","stewardRef":"sam",
                         "dataset":"%s","grain":"%s","profile":%s,%s}
                        """
                                .formatted(key, label, key, label, PROFILE, fields));
        int rev = 0;
        for (var step : List.of("validate", "submit", "review", "publish")) {
            String path = ROOT + "/bundles/" + id + "/" + step;
            call(
                    json(
                            post(path),
                            rev < 2 ? steward : admin,
                            q("{'expectedRev':" + (++rev) + ",'approved':true}")));
        }
        return id;
    }

    private String relation(String from, String to, boolean event) throws Exception {
        return draft(
                """
                {"id":"","revision":0,"kind":"RELATION","key":"%s","label":"%s","domain":"trade","stewardRef":"sam",
                 "relation":{"source":{"kind":"OBJECT","id":"%s","revision":1},"target":{"kind":"OBJECT","id":"%s","revision":1},
                  "cardinality":"MANY_TO_ONE","optional":false,"keyPairs":[{"from":"field_2","to":"field_2"}],
                  "timeBinding":{"mode":"%s","factTime":%s,"validFrom":"field_4","validTo":"field_5","zone":"Asia/Shanghai","precision":"DATE"}}}
                """
                        .formatted(
                                event ? "assigned_then" : "assigned_day",
                                event ? "回款时片区" : "观察日片区",
                                from,
                                to,
                                event ? "AT_EVENT" : "AS_OF",
                                event ? "\"field_1\"" : "null"));
    }

    private void certify(String then, String day) throws Exception {
        var pins =
                List.of(Map.of("id", then, "expectedRev", 1), Map.of("id", day, "expectedRev", 1));
        String members =
                mapper.writeValueAsString(Map.of("members", pins, "refreshReferences", false));
        var release =
                call(
                        json(post(ROOT + "/bundles"), steward, members)
                                .header("Idempotency-Key", "chat-bundle"));
        var base = ROOT + "/releases/" + release.path("id").asString();
        var check =
                call(
                        json(
                                        post(base + "/validate"),
                                        admin,
                                        q(
                                                "{'expectedRev':1,'mode':'DATA','observed':'"
                                                        + DAY
                                                        + "'}"))
                                .header("Idempotency-Key", "chat-check"));
        var checked =
                waitUntil(
                        ROOT + "/validations/" + check.path("id").asString(),
                        admin,
                        r -> !"RUNNING".equals(r.path("state").asString()));
        assertThat(checked.path("state").asString()).as("%s", checked).isEqualTo("REVIEWABLE");
        int rev = 3;
        for (var step : List.of("SUBMIT", "APPROVE", "PUBLISH")) {
            call(
                    json(
                            post(base + "/decide"),
                            rev == 3 ? steward : admin,
                            q("{'expectedRev':" + (rev++) + ",'action':'" + step + "'}")));
        }
    }

    @BeforeAll
    void prepare() throws Exception {
        steward = token("sam");
        admin = token("ada");
        user = token("alice");
        String csv =
                """
                回款日期,客户编码,回款金额,生效日期,结束日期,归属片区
                2026-01-20,C7,100,2026-01-01,2026-02-01,华东
                2026-02-01,C7,200,2026-02-01,2027-01-01,华南
                """;
        var data =
                new MockMultipartFile(
                        "file", "receipts.csv", "text/csv", csv.getBytes(StandardCharsets.UTF_8));
        mvc.perform(
                        multipart("/api/v1/datasources/upload")
                                .file(data)
                                .param("key", "receipt_rows")
                                .param("name", "回款归属样本")
                                .header("Authorization", "Bearer " + steward))
                .andExpect(status().isCreated());
        publishDataset("receipt_details", true);
        publishDataset("receipt_history", false);
        var from =
                publish(
                        "receipt_details",
                        "回款记录",
                        """
                        "identityFields":["field_2","field_1"],"metricRefs":["receipt_amount"]
                        """);
        var to =
                publish(
                        "receipt_history",
                        "归属记录",
                        """
                        "identityFields":["field_2","field_4"],"properties":[{"id":"area","field":"field_6","semanticType":"DIMENSION","role":"归属片区"}]
                        """);
        certify(relation(from, to, true), relation(from, to, false));
    }

    private void mode(String value) throws Exception {
        var settings = (ObjectNode) call(as(get(PILOTS), admin));
        settings.put("multiFact", true).put("temporal", true).put("businessChatMode", value);
        call(json(put(PILOTS), admin, settings.toString()));
    }

    private String session() throws Exception {
        return "/api/v1/sessions/"
                + call(json(post("/api/v1/sessions"), user, q("{'title':'历史归属'}")))
                        .path("id")
                        .asString();
    }

    private JsonNode message(String path, String text) throws Exception {
        String body =
                mapper.writeValueAsString(
                        Map.of("text", text, "businessCardsVersion", 1, "datasets", List.of()));
        return send(path, "messages", body);
    }

    private JsonNode send(String path, String operation, String body) throws Exception {
        int size = call(as(get(path + "/history"), user)).size();
        submit(path, operation, body, 202);
        var log =
                waitUntil(
                        path + "/history",
                        user,
                        events ->
                                events.size() > size
                                        && events.get(events.size() - 1)
                                                .path("type")
                                                .asString()
                                                .equals("turn_done"));
        return log.get(log.size() - 2);
    }

    @Test
    void governedPreviewKeepsExistingContract() throws Exception {
        mode("OFF");
        var path = session();
        String id = path.substring(path.lastIndexOf('/') + 1);
        var input =
                Map.of(
                        "session",
                        id,
                        "datasets",
                        List.of(),
                        "text",
                        QUESTION.replace("按归属片区", "按发生时归属 按归属片区"));
        var plan =
                call(
                        json(
                                post(ROOT + "/explore/interpret"),
                                user,
                                mapper.writeValueAsString(input)));
        assertThat(plan.toString()).contains("回款时片区");
        assertThat(call(as(get(path + "/history"), user)).size()).isZero();
        var request =
                Map.of("session", id, "datasets", List.of(), "id", plan.path("id").asString());
        mvc.perform(json(post(ROOT + "/explore/execute"), user, mapper.writeValueAsString(request)))
                .andExpect(status().isNoContent());
        var log = call(as(get(path + "/history"), user));
        assertThat(totals(log.at("/2/payload/result/rows")))
                .isEqualTo(Map.of("华东", 100, "华南", 200));
    }

    private JsonNode ask(String path) throws Exception {
        var card = message(path, QUESTION);
        assertThat(card.path("type").asString()).as("%s", card).isEqualTo("business_clarification");
        assertThat(card.at("/payload/options").size()).isEqualTo(2);
        assertThat(card.toString())
                .contains("回款时片区", "观察日片区")
                .doesNotContain("resultId", "uploaded_data");
        return card;
    }

    private String action(JsonNode card, String key) {
        return mapper.writeValueAsString(
                Map.of("cardSeq", card.path("seq").asLong(), "action", key, "datasets", List.of()));
    }

    private JsonNode select(String path, JsonNode card, String label) throws Exception {
        for (var option : card.at("/payload/options")) {
            if (option.path("label").asString().contains(label)) {
                var request = (ObjectNode) mapper.readTree(action(card, "select"));
                request.put("option", option.path("id").asString());
                return send(path, "business-actions", request.toString());
            }
        }
        throw new AssertionError("没有对应的归属选项：" + card);
    }

    private JsonNode confirm(String path, JsonNode card) throws Exception {
        assertThat(card.path("type").asString()).as("%s", card).isEqualTo("business_preview");
        assertThat(card.toString())
                .contains("2026-01-01", "2026-02-28")
                .doesNotContain("resultId", "uploaded_data");
        assertThat(call(as(get(path + "/history"), user)).toString()).doesNotContain("resultId");
        var reply = send(path, "business-actions", action(card, "confirm"));
        assertThat(reply.path("type").asString()).as("%s", reply).isEqualTo("answer");
        assertThat(reply.at("/payload/source").asString()).isEqualTo("ontology");
        assertThat(reply.at("/payload/objectRefs").size()).isEqualTo(3);
        assertThat(reply.toString()).doesNotContain("uploaded_data");
        return reply.at("/payload/result/rows");
    }

    private void conflict(String path, String body) throws Exception {
        submit(path, "business-actions", body, 409);
    }

    private Map<String, Integer> totals(JsonNode rows) {
        Map<String, Integer> result = new java.util.HashMap<>();
        for (var row : rows) {
            String label = row.path(area).asString();
            assertThat(result).doesNotContainKey(label);
            result.put(label, row.path("receipt_amount").asInt());
        }
        return result;
    }

    @Test
    void resolvesEventTimeWithTextAndConsumesOnlyOnce() throws Exception {
        mode("ACTIVE");
        var path = session();
        var choice = ask(path);
        var preview = message(path, "按回款当天算");
        assertThat(preview.toString()).contains("回款时片区");
        conflict(path, action(choice, "confirm"));
        var rows = confirm(path, preview);
        assertThat(totals(rows)).isEqualTo(Map.of("华东", 100, "华南", 200));
        conflict(path, action(preview, "confirm"));
        var log = call(as(get(path + "/history"), user));
        assertThat(log.valueStream().map(e -> e.path("type").asString()).toList())
                .containsExactly(
                        "user_message",
                        "intent",
                        "business_clarification",
                        "turn_done",
                        "user_message",
                        "intent",
                        "business_preview",
                        "turn_done",
                        "user_message",
                        "intent",
                        "answer",
                        "turn_done");
        assertThat(log.at("/2/payload/actionable").asBoolean()).isFalse();
        assertThat(log.at("/6/payload/actionable").asBoolean()).isFalse();
    }

    @Test
    void observationDateChangesAssignmentButNotTheRange() throws Exception {
        mode("ACTIVE");
        var path = session();
        var date = select(path, ask(path), "观察日片区");
        assertThat(date.at("/payload/precision").asString()).isEqualTo("DATE");
        var request = (ObjectNode) mapper.readTree(action(date, "setAsOf"));
        request.put("asOf", DAY);
        var preview = send(path, "business-actions", request.toString());
        assertThat(preview.toString()).contains("观察日片区");
        assertThat(totals(confirm(path, preview))).isEqualTo(Map.of("华南", 300));
    }

    @Test
    void changedScopeAnotherSessionAndRollbackRejectOldConfirmation() throws Exception {
        mode("ACTIVE");
        var path = session();
        var preview = select(path, ask(path), "回款时片区");
        assertThat(preview.path("type").asString()).isEqualTo("business_preview");
        var body = action(preview, "confirm");
        conflict(session(), body);
        var changed = (ObjectNode) mapper.readTree(body);
        changed.putArray("datasets").add("ds_trade");
        conflict(path, changed.toString());
        mode("OFF");
        conflict(path, body);
        assertThat(call(as(get(path + "/history"), user)).toString()).doesNotContain("resultId");
    }

    @Test
    void cancelAndNewQuestionsInvalidateTheCurrentCard() throws Exception {
        mode("ACTIVE");
        var path = session();
        var preview = select(path, ask(path), "回款时片区");
        send(path, "business-actions", action(preview, "cancel"));
        conflict(path, action(preview, "confirm"));
        assertThat(call(as(get(path + "/history"), user)).toString()).doesNotContain("resultId");
        var next = select(path, ask(path), "回款时片区");
        assertThat(message(path, "上周GMV是多少").path("type").asString()).isEqualTo("answer");
        conflict(path, action(next, "confirm"));
    }

    @Test
    void ordinaryQuestionsAndShadowDoNotCreateBusinessCards() throws Exception {
        for (String setting : List.of("OFF", "SHADOW", "ACTIVE")) {
            mode(setting);
            var ordinary = message(session(), "上周GMV是多少");
            assertThat(ordinary.path("type").asString()).isEqualTo("answer");
            if (!"ACTIVE".equals(setting)) {
                var result = message(session(), QUESTION);
                assertThat(result.path("type").asString()).doesNotStartWith("business_");
            }
        }
    }

    @Test
    void timedOutPreviewBecomesReadOnlyAndCannotExecute() throws Exception {
        mode("ACTIVE");
        var path = session();
        var preview = select(path, ask(path), "回款时片区");
        var expiry = Instant.parse(preview.at("/payload/expiresAt").asString());
        assertThat(expiry).isAfter(Instant.now()).isBeforeOrEqualTo(Instant.now().plusSeconds(300));
        business.expireAt(expiry.plusSeconds(1));
        conflict(path, action(preview, "confirm"));
        var log = call(as(get(path + "/history"), user));
        assertThat(log.at("/6/payload/actionable").asBoolean()).isFalse();
        assertThat(log.toString()).doesNotContain("resultId", "回款时片区", "cardKey");
    }

    @Test
    void unknownOptionAndInjectedSelectionAreRejectedBeforeAcceptingTheAction() throws Exception {
        mode("ACTIVE");
        var path = session();
        var choice = ask(path);
        var unknown = (ObjectNode) mapper.readTree(action(choice, "select"));
        unknown.put("option", "missing-option");
        submit(path, "business-actions", unknown.toString(), 400);
        var preview = select(path, choice, "回款时片区");
        var injected = (ObjectNode) mapper.readTree(action(preview, "confirm"));
        injected.putObject("selection").put("groupKey", "province");
        submit(path, "business-actions", injected.toString(), 400);
        var log = call(as(get(path + "/history"), user));
        assertThat(log.size()).isEqualTo(8);
        assertThat(log.toString()).doesNotContain("resultId", "missing-option", "province");
        assertThat(log.at("/6/payload/actionable").asBoolean()).isTrue();
    }

    @Test
    void adjustingAnAssignmentRevokesTheOriginalPreview() throws Exception {
        mode("ACTIVE");
        var path = session();
        var first = select(path, ask(path), "回款时片区");
        var choice = send(path, "business-actions", action(first, "adjust"));
        assertThat(choice.path("type").asString()).isEqualTo("business_clarification");
        assertThat(choice.at("/payload/options").size()).isEqualTo(2);
        conflict(path, action(first, "confirm"));
        var second = select(path, choice, "回款时片区");
        assertThat(second.path("seq").asLong()).isGreaterThan(first.path("seq").asLong());
        conflict(path, action(first, "confirm"));
        assertThat(totals(confirm(path, second))).isEqualTo(Map.of("华东", 100, "华南", 200));
    }

    @Test
    void freshMessageDoesNotFillThePreviousAssignment() throws Exception {
        mode("ACTIVE");
        var path = session();
        var choice = ask(path);
        var body =
                mapper.writeValueAsString(
                        Map.of("text", "按回款当天算", "businessCardsVersion", 1, "fresh", true));
        var reply = send(path, "messages", body);
        assertThat(reply.path("type").asString()).isNotIn("business_preview", "answer");
        var log = call(as(get(path + "/history"), user));
        assertThat(log.at("/2/payload/actionable").asBoolean()).isFalse();
        assertThat(log.toString()).doesNotContain("resultId");
        conflict(path, action(choice, "cancel"));
    }

    @Test
    void anOlderClientRetainsOrdinaryRoutingWithoutTheCardProtocol() throws Exception {
        mode("ACTIVE");
        var path = session();
        var reply = send(path, "messages", mapper.writeValueAsString(Map.of("text", QUESTION)));
        assertThat(reply.path("type").asString()).isEqualTo("answer");
        assertThat(reply.at("/payload/source").asString()).isEqualTo("rule");
        assertThat(call(as(get(path + "/history"), user)).toString())
                .doesNotContain("business_clarification", "business_preview");
    }

    @Test
    void objectAnswerSeparatesThePreviousOrdinaryFrameFromLaterFollowUps() throws Exception {
        mode("ACTIVE");
        var path = session();
        var ordinary = message(path, "上周按渠道看GMV");
        assertThat(ordinary.path("type").asString()).isEqualTo("answer");
        var preview = select(path, ask(path), "回款时片区");
        assertThat(preview.path("type").asString()).isEqualTo("business_preview");
        var answer = send(path, "business-actions", action(preview, "confirm"));
        assertThat(answer.at("/payload/source").asString()).isEqualTo("ontology");
        var followUp = message(path, "改成上个月呢");
        assertThat(followUp.path("type").asString()).isNotIn("answer", "business_preview");
        var log = call(as(get(path + "/history"), user));
        assertThat(
                        log.valueStream()
                                .filter(e -> "answer".equals(e.path("type").asString()))
                                .count())
                .isEqualTo(2);
    }

    // 结束事件先于调度占位释放。只重试明确未接收的暂忙请求，不能把暂忙当作撤票证据。
    private void submit(String path, String operation, String body, int expected) throws Exception {
        long deadline = System.nanoTime() + Duration.ofSeconds(5).toNanos();
        do {
            var response =
                    mvc.perform(json(post(path + "/" + operation), user, body))
                            .andReturn()
                            .getResponse();
            var data = response.getContentAsString(StandardCharsets.UTF_8);
            if (response.getStatus() != 409 || !data.contains("当前会话还在处理上一条请求")) {
                assertThat(response.getStatus()).as("%s", data).isEqualTo(expected);
                return;
            }
            Thread.sleep(25);
        } while (System.nanoTime() < deadline);
        throw new AssertionError("前一轮会话占位没有释放");
    }

    @Test
    void anExecutingConfirmationBlocksAnotherActionAndOrdinaryMessages(
            @Autowired SessionEventStore events) throws Exception {
        mode("ACTIVE");
        String path = session();
        var preview = select(path, ask(path), "回款时片区");
        var request = action(preview, "confirm");
        String sessionId = path.substring(path.lastIndexOf('/') + 1);
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        // 请求已接收但尚未执行业务取数，确认此时普通消息和重复动作都不能被接收。
        try (var subscription =
                events.subscribe(
                        sessionId,
                        event -> {
                            if ("user_message".equals(event.type())) {
                                entered.countDown();
                                try {
                                    if (!release.await(30, TimeUnit.SECONDS)) {
                                        throw new AssertionError("等待释放确认请求超时");
                                    }
                                } catch (InterruptedException ex) {
                                    Thread.currentThread().interrupt();
                                    throw new AssertionError(ex);
                                }
                            }
                        })) {
            try {
                submit(path, "business-actions", request, 202);
                assertThat(entered.await(20, TimeUnit.SECONDS)).isTrue();
                mvc.perform(json(post(path + "/messages"), user, q("{'text':'上周GMV是多少'}")))
                        .andExpect(status().isConflict());
                mvc.perform(json(post(path + "/business-actions"), user, request))
                        .andExpect(status().isConflict());
            } finally {
                release.countDown();
            }
        }
        var log =
                waitUntil(
                        path + "/history",
                        user,
                        result ->
                                result.size() >= 12
                                        && "turn_done".equals(result.at("/11/type").asString()));
        assertThat(log.size()).isEqualTo(12);
        assertThat(totals(log.at("/10/payload/result/rows")))
                .isEqualTo(Map.of("华东", 100, "华南", 200));
        conflict(path, request);
        assertThat(message(path, "上周GMV是多少").path("type").asString()).isEqualTo("answer");
    }

    @Test
    void acknowledgementCannotExecuteOrLeaveAnOlderPreviewUsable() throws Exception {
        mode("ACTIVE");
        var path = session();
        var original = select(path, ask(path), "回款时片区");
        var shown = message(path, "好的");
        assertThat(shown.path("type").asString()).isEqualTo("business_preview");
        conflict(path, action(original, "confirm"));
        assertThat(totals(confirm(path, shown))).isEqualTo(Map.of("华东", 100, "华南", 200));
    }

    @Test
    void oldSettingsAndDisabledTemporalDoNotEnableExecution() throws Exception {
        mode("ACTIVE");
        var settings = (ObjectNode) call(as(get(PILOTS), admin));
        settings.remove("businessChatMode");
        settings.put("temporal", false);
        var updated = call(json(put(PILOTS), admin, settings.toString()));
        assertThat(updated.path("businessChatMode").asString()).isEqualTo("ACTIVE");
        var path = session();
        var stopped = message(path, QUESTION);
        assertThat(stopped.path("type").asString()).isEqualTo("dialogue");
        assertThat(stopped.toString()).contains("未启用");
        assertThat(call(as(get(path + "/history"), user)).toString()).doesNotContain("resultId");
    }

    /** 在额外发布了历史关系的目录里，对照三种模式是否会抢走原题。完整答案由原评测集另测。 */
    @Test
    void existingQuestionSetStillUsesOrdinaryDispatch() throws Exception {
        var yaml = tools.jackson.dataformat.yaml.YAMLMapper.builder().build();
        try (var stream = BusinessTurnApiTest.class.getResourceAsStream("/eval/questions.yaml")) {
            var questions = yaml.readTree(stream).path("questions");
            assertThat(questions.size()).isEqualTo(428);
            var actor = io.staffos.query.demo.DemoModel.steward("business-routing-check");
            for (String setting : List.of("OFF", "SHADOW", "ACTIVE")) {
                mode(setting);
                for (var q : questions) {
                    var route = business.route();
                    route.inspect("route-probe", actor, q.path("q").asString(), List.of(), true);
                    assertThat(route.business())
                            .as("%s %s", setting, q.path("id").asString())
                            .isFalse();
                }
            }
        }
    }

    @Test
    void expiredAfterAcceptanceFinishesExactlyOneTurn(
            @Autowired io.staffos.common.ScopeResolver resolver) throws Exception {
        mode("ACTIVE");
        var path = session();
        var preview = select(path, ask(path), "回款时片区");
        var scope = resolver.resolve(io.staffos.query.demo.DemoModel.analyst("alice", "华东"));
        var accepted =
                business.action(
                        path.substring(path.lastIndexOf('/') + 1),
                        scope,
                        new BusinessTurnService.Action(
                                preview.path("seq").asLong(), "confirm", null, null, List.of()),
                        java.util.function.UnaryOperator.identity());
        business.expireAt(Instant.now().plusSeconds(301));
        accepted.run();
        var log = call(as(get(path + "/history"), user));
        assertThat(log.size()).isEqualTo(12);
        assertThat(log.at("/8/type").asString()).isEqualTo("user_message");
        assertThat(log.at("/10/type").asString()).isEqualTo("error");
        assertThat(log.at("/11/type").asString()).isEqualTo("turn_done");
        assertThat(log.toString()).doesNotContain("resultId");
    }

    @Test
    void aManualQueryBreaksThePendingChoice() throws Exception {
        mode("ACTIVE");
        var path = session();
        var card = ask(path);
        var id = path.substring(path.lastIndexOf('/') + 1);
        var input =
                Map.of(
                        "session",
                        id,
                        "datasets",
                        List.of(),
                        "text",
                        QUESTION.replace("按归属片区", "按发生时归属 按归属片区"));
        var plan =
                call(
                        json(
                                post(ROOT + "/explore/interpret"),
                                user,
                                mapper.writeValueAsString(input)));
        var request =
                Map.of("session", id, "datasets", List.of(), "id", plan.path("id").asString());
        mvc.perform(json(post(ROOT + "/explore/execute"), user, mapper.writeValueAsString(request)))
                .andExpect(status().isNoContent());
        conflict(path, action(card, "cancel"));
        var follow = message(path, "按发生时");
        assertThat(follow.path("type").asString()).isNotIn("answer", "business_preview");
    }

    @Test
    void acceptedChoiceSurvivesPilotRevocationAsAnError(
            @Autowired io.staffos.common.ScopeResolver resolver) throws Exception {
        mode("ACTIVE");
        var path = session();
        var card = ask(path);
        var scope = resolver.resolve(io.staffos.query.demo.DemoModel.analyst("alice", "华东"));
        var accepted =
                business.action(
                        path.substring(path.lastIndexOf('/') + 1),
                        scope,
                        new BusinessTurnService.Action(
                                card.path("seq").asLong(),
                                "select",
                                card.at("/payload/options/0/id").asString(),
                                null,
                                List.of()),
                        java.util.function.UnaryOperator.identity());
        mode("OFF");
        accepted.run();
        var log = call(as(get(path + "/history"), user));
        assertThat(log.size()).isEqualTo(8);
        assertThat(log.at("/4/type").asString()).isEqualTo("user_message");
        assertThat(log.at("/6/type").asString()).isEqualTo("error");
        assertThat(log.at("/6/payload/code").asString()).isEqualTo("CONFLICT");
        assertThat(log.at("/7/type").asString()).isEqualTo("turn_done");
        assertThat(log.toString()).doesNotContain("resultId", "business_preview");
    }
}
