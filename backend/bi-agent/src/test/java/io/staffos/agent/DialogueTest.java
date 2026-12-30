package io.staffos.agent;

import static org.assertj.core.api.Assertions.assertThat;

import io.staffos.agent.event.EventType;
import io.staffos.agent.event.SessionEvent;
import io.staffos.agent.nlq.ParseOutcome;
import io.staffos.agent.nlq.QuestionParser;
import io.staffos.agent.route.Intent;
import io.staffos.common.Scope;
import io.staffos.query.demo.DemoModel;
import io.staffos.semantic.model.SemanticModel;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class DialogueTest {
    private static final AgentFixture F = new AgentFixture();
    private final Scope alice = DemoModel.steward("alice");
    private final String sid = F.agent.createSession(alice, "问数分流").id();

    private List<SessionEvent> ask(String q) {
        long before = F.events.after(sid, 0).size();
        F.agent.ask(sid, q, alice);
        return F.events.after(sid, before);
    }

    private SessionEvent dialogue(String q) {
        var turn = ask(q);
        assertThat(turn)
                .extracting(SessionEvent::type)
                .containsExactly("user_message", "intent", "dialogue", "turn_done");
        return turn.get(2);
    }

    @Test
    void casualTermsInUnknownGroupingMustNotHideTheRequestedMetric() {
        for (String group : List.of("天气", "星期几")) {
            var turn = ask("上周按" + group + "分组的GMV");
            assertThat(turn)
                    .extracting(SessionEvent::type)
                    .contains("clarification")
                    .doesNotContain("answer", "dialogue");
            assertThat(turn.toString()).contains(group);
            if (group.equals("天气")) {
                assertThat(turn.get(2).payload().get("question").toString())
                        .contains("天气")
                        .doesNotContain("组的");
            }
        }
        dialogue("今天天气怎么样");
    }

    @Test
    void keepTheLeadingCharacterOfUnknownDimensions() {
        var turn = ask("上月每家分支机构的GMV");
        assertThat(turn)
                .extracting(SessionEvent::type)
                .contains("clarification")
                .doesNotContain("answer");
        assertThat(turn.get(2).payload().get("question").toString()).contains("分支机构");
    }

    @ParameterizedTest
    @CsvSource({
        "为什么天空是蓝色的, UNKNOWN",
        "今天星期几, CHAT",
        "只解释GMV口径，不要查上周的数据, METADATA",
        "GMV的单位呢, METADATA",
        "GMV属于哪个数据集, METADATA",
        "你好，你是谁, CHAT",
        "今天过得怎么样, CHAT",
        "上周，GMV的定义是什么, METADATA",
        "GMV代表什么, METADATA",
        "GMV是怎么来的, METADATA",
        "有什么可以用的指标, METADATA",
        "有哪些可用的数据, DISCOVERY",
        "你好！, CHAT",
        "谢谢你, CHAT",
        "Hi, CHAT",
        "你是谁, CHAT",
        "再见, CHAT",
        "今天天气怎么样, CHAT",
        "怎么使用, HELP",
        "如何生成周报, HELP",
        "你能做什么, HELP",
        "帮我看看, UNKNOWN",
        "有哪些可用的数据集, DISCOVERY",
        "我能查哪些数据, DISCOVERY",
        "有哪些数据源, DISCOVERY",
        "有哪些指标, METADATA",
        "交易渠道日汇总有哪些字段, METADATA",
        "GMV 是怎么算的, METADATA",
        "库存日快照有哪些指标, METADATA",
        "支付转化率的定义, METADATA",
        "GMV支持哪些维度, METADATA",
        "什么是销售额, METADATA",
        "可以按哪些维度分析, METADATA",
        "GMV来自哪里, METADATA",
        "有什么可用的指标, METADATA",
        "GMV有哪些相关指标, DISCOVERY",
        "GMV是什么, METADATA",
        "GMV环比是什么, METADATA",
        "日均GMV是什么, METADATA",
        "上周GMV的口径是什么, METADATA",
        "上周GMV是什么意思, METADATA",
        "上周GMV的统计范围是什么, METADATA",
        "最新的GMV定义是什么, METADATA",
        "近30天GMV的单位是什么, METADATA"
    })
    void noDataWorkForConversation(String q, String intent) {
        var turn = ask(q);
        assertThat(turn)
                .extracting(SessionEvent::type)
                .containsExactly("user_message", "intent", "dialogue", "turn_done");
        assertThat(turn.get(1).payload()).containsEntry("intent", intent);
        assertThat(turn.get(2).payload()).doesNotContainKeys("query", "result", "frame", "chart");
    }

    /** 句尾「是什么」问的是数，不是口径。 */
    @ParameterizedTest
    @CsvSource({
        "上周GMV最高的渠道是什么, QUERY",
        "上周GMV最高的渠道是啥？, QUERY",
        "上周GMV环比下降最多的十个渠道是什么, QUERY",
        "GMV排名前三的省份是什么, QUERY",
        "GMV最低的大区是什么呢, QUERY",
        "上周GMV是什么, QUERY",
        "上周GMV下滑的原因是什么, ANALYSIS",
        "GMV下滑的原因是什么, ANALYSIS"
    })
    void askingWhatAFigureIsRunsAQuery(String q, String intent) {
        var turn = ask(q);
        assertThat(turn.get(1).payload()).containsEntry("intent", intent);
        assertThat(turn).extracting(SessionEvent::type).doesNotContain("dialogue");
    }

    @ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(
            strings = {"上月按经营口径列出成交额超过500元的渠道和金额", "昨天列出库存量不低于50件的品类和实际数量，沿用原口径"})
    void explicitThresholdAndValuesAreNotDefinitionQuestions(String text) {
        var turn = ask(text);
        assertThat(turn.get(1).payload()).containsEntry("intent", "QUERY");
        assertThat(turn).extracting(SessionEvent::type).doesNotContain(EventType.DIALOGUE);
    }

    @Test
    void definitionsAndDatasetFocus() {
        assertThat(dialogue("有哪些可用的数据集").payload().toString()).contains("交易渠道日汇总", "库存日快照");
        assertThat(dialogue("库存日快照有哪些指标").payload().toString())
                .contains("期末库存")
                .doesNotContain("GMV");
        assertThat(dialogue("它有哪些维度").payload().toString()).contains("品类").doesNotContain("渠道");
        assertThat(dialogue("GMV怎么计算").payload().get("text").toString())
                .contains("默认口径 v2", "支付金额", "求和", "剔除测试账号", "CNY")
                .doesNotContain("pay_amount", "fct_");
        assertThat(dialogue("可以按哪些维度分析").payload().get("text").toString())
                .contains("GMV", "大区", "渠道")
                .doesNotContain("品类");
        var query = ask("那帮我看看上周各渠道的情况");
        assertThat(query.get(2).payload()).containsEntry("standalone", "上周按渠道的GMV");
    }

    @Test
    void neverReplacesQueryFrameWithAnAside() {
        ask("上周GMV是多少");
        dialogue("GMV的统计口径是什么？");
        dialogue("谢谢");
        assertThat(ask("那华东呢").get(2).payload()).containsEntry("standalone", "上周华东的GMV");
        dialogue("支付转化率是怎么算的");
        F.agent.ask(sid, "按渠道拆开", alice, new AgentService.Ask(true, null));
        assertThat(F.events.after(sid, 0).getLast().payload())
                .containsEntry("awaiting", "clarification");
    }

    @Test
    void mixedRequestRunsExactlyOneQuery() {
        var turn = ask("解释一下 GMV 的口径，再看看最近一个月的趋势");
        assertThat(turn)
                .extracting(SessionEvent::type)
                .containsExactly("user_message", "intent", "dialogue", "answer", "turn_done");
        assertThat(turn.get(2).payload()).containsEntry("metric", "gmv");
        assertThat(turn.get(3).payload().get("frame").toString())
                .contains("last_n_months", "gmv", "day");
        assertThat(ask("你好，帮我查一下上周订单数，谢谢").get(2).payload()).containsEntry("standalone", "上周的订单数");
    }

    @Test
    void noHiddenDataInCardsOrReferences() {
        var guest = DemoModel.guest("guest");
        var old = dialogue("GMV的口径是什么");
        assertThat(F.agent.visibleEvent(old, guest).payload().toString())
                .doesNotContain("GMV", "gmv");
        var id = F.agent.createSession(guest, "目录").id();
        F.agent.ask(id, "有哪些可用的数据集", guest);
        assertThat(F.events.after(id, 0).get(2).payload().toString())
                .contains("订单数")
                .doesNotContain("GMV", "退款金额", "支付金额");
        F.agent.ask(
                sid,
                "有哪些可用的数据集",
                alice,
                new AgentService.Ask(false, null, List.of("ds_inventory")));
        var history = F.events.after(sid, 0);
        assertThat(history.get(history.size() - 2).payload().toString())
                .contains("库存日快照")
                .doesNotContain("GMV", "渠道");
    }

    @Test
    void onlyAmbiguousMessagesUseTheClassifierAndNoModelCanForceExecution() {
        var calls = new AtomicInteger();
        var fixture =
                new AgentFixture(
                        new QuestionParser() {
                            @Override
                            public ParseOutcome parse(String q, SemanticModel model, Scope scope) {
                                throw new AssertionError("非取数请求不能进入查询");
                            }

                            @Override
                            public Intent classify(String q, Scope scope, String id) {
                                return switch (calls.incrementAndGet()) {
                                    case 1 -> Intent.DISCOVERY;
                                    case 2 -> Intent.REPORT;
                                    default -> throw new IllegalArgumentException("不可用");
                                };
                            }
                        });
        var id = fixture.agent.createSession(alice, "模型分流").id();
        for (String q : List.of("你好", "GMV是什么", "从何开始探索", "讲个故事", "聊点别的")) {
            fixture.agent.ask(id, q, alice);
        }
        assertThat(calls).hasValue(3);
        assertThat(
                        fixture.events.after(id, 0).stream()
                                .filter(e -> e.type().equals("intent"))
                                .map(e -> e.payload().get("intent")))
                .containsExactly("CHAT", "METADATA", "DISCOVERY", "UNKNOWN", "UNKNOWN");
    }

    @Test
    void llmRepliesForChatHelpAndCatalogCuesWithoutHardcodedRules() {
        var llm =
                new io.staffos.agent.nlq.LlmQuestionParser(
                        (system, user) -> {
                            if (system.contains("LIST_ALL") && system.contains("RECOMMEND")) {
                                return user.contains("销售")
                                        ? "{\"action\":\"RECOMMEND\",\"topic\":\"GMV\","
                                                + "\"referenceFocus\":false}"
                                        : "{\"action\":\"LIST_ALL\",\"topic\":\"\","
                                                + "\"referenceFocus\":false}";
                            }
                            if (system.contains("DIMENSIONS")) {
                                return "{\"action\":\"DIMENSIONS\",\"topic\":\"\","
                                        + "\"referenceFocus\":true}";
                            }
                            if (user.contains("谢谢")) {
                                return "不客气，随时可以继续问数。";
                            }
                            if (user.contains("怎么使用")) {
                                return "你可以先查看数据集，或直接提问指标。";
                            }
                            return "请告诉我你想查的指标或数据。";
                        },
                        F.queries,
                        new io.staffos.agent.nlq.RuleBasedQuestionParser(F.queries));
        var fixture = new AgentFixture(llm);
        var id = fixture.agent.createSession(alice, "模型对话").id();

        fixture.agent.ask(id, "谢谢你", alice);
        fixture.agent.ask(id, "怎么使用", alice);
        fixture.agent.ask(id, "帮我看看", alice);
        fixture.agent.ask(id, "GMV怎么计算", alice);
        fixture.agent.ask(id, "可以按哪些维度分析", alice);

        var dialogues =
                fixture.events.after(id, 0).stream()
                        .filter(e -> e.type().equals(EventType.DIALOGUE))
                        .map(e -> e.payload().get("text").toString())
                        .toList();
        assertThat(dialogues).hasSize(5);
        assertThat(dialogues.get(0)).isEqualTo("不客气，随时可以继续问数。");
        assertThat(dialogues.get(1)).isEqualTo("你可以先查看数据集，或直接提问指标。");
        assertThat(dialogues.get(2)).isEqualTo("请告诉我你想查的指标或数据。");
        assertThat(dialogues.get(3)).contains("GMV", "默认口径");
        assertThat(dialogues.get(4)).contains("GMV", "可用的分组维度", "大区", "渠道").doesNotContain("品类");
    }

    @Test
    void invalidOrUnavailableLlmFallsBackCleanlyWithoutKeywordMatching() {
        var broken =
                new io.staffos.agent.nlq.LlmQuestionParser(
                        (system, user) -> "not-json",
                        F.queries,
                        new io.staffos.agent.nlq.RuleBasedQuestionParser(F.queries));
        assertThat(broken.catalogCue(Intent.DISCOVERY, "有哪些数据集", alice, "")).isEmpty();
        assertThat(broken.catalogCue(Intent.METADATA, "有哪些维度", alice, "")).isEmpty();

        var blank =
                new io.staffos.agent.nlq.LlmQuestionParser(
                        (system, user) -> "   ",
                        F.queries,
                        new io.staffos.agent.nlq.RuleBasedQuestionParser(F.queries));
        assertThat(blank.converse(Intent.CHAT, "谢谢", alice, "")).isEmpty();

        var reply = dialogue("谢谢你");
        assertThat(reply.payload().get("text").toString()).contains("智析助手");
        assertThat(reply.payload()).containsKey("prompts");
    }

    @Test
    void unknownTurnUsesClassifierWhileExplicitRefusalStaysBlocked() {
        var calls = new AtomicInteger();
        var fixture =
                new AgentFixture(
                        new QuestionParser() {
                            @Override
                            public ParseOutcome parse(String q, SemanticModel model, Scope scope) {
                                throw new AssertionError("非取数请求不能进入查询");
                            }

                            @Override
                            public Intent classify(String q, Scope scope, String id) {
                                calls.incrementAndGet();
                                return q.contains("help") ? Intent.HELP : Intent.DISCOVERY;
                            }
                        });
        var id = fixture.agent.createSession(alice, "未识别分流").id();
        fixture.agent.ask(id, "不要查上周GMV", alice);
        fixture.agent.ask(id, "Can you help me explore?", alice);
        fixture.agent.ask(id, "为什么天空是蓝色的", alice);

        assertThat(calls).hasValue(2);
        assertThat(
                        fixture.events.after(id, 0).stream()
                                .filter(e -> e.type().equals(EventType.INTENT))
                                .map(e -> e.payload().get("intent")))
                .containsExactly("UNKNOWN", "HELP", "DISCOVERY");
    }

    @Test
    void catalogRecommendationDrivesDiscoveryWithoutHardcodedInterestWords() {
        var fixture =
                new AgentFixture(
                        new QuestionParser() {
                            @Override
                            public ParseOutcome parse(String q, SemanticModel model, Scope scope) {
                                throw new AssertionError("目录发现不能进入查询");
                            }

                            @Override
                            public List<String> recommend(
                                    String text, SemanticModel model, Scope scope, String modelId) {
                                return text.contains("营收") ? List.of("gmv") : List.of();
                            }
                        });
        var id = fixture.agent.createSession(alice, "目录推荐分流").id();
        fixture.agent.ask(id, "营收表现", alice);
        var events = fixture.events.after(id, 0);
        assertThat(events)
                .extracting(SessionEvent::type)
                .containsExactly("user_message", "intent", "dialogue", "turn_done");
        assertThat(events.get(1).payload()).containsEntry("intent", "DISCOVERY");
        assertThat(events.get(2).payload().toString()).contains("GMV");
    }

    @Test
    void metadataFallbackListsMetricsAndRequiresReferenceBeforeReusingFocus() {
        var freshId = F.agent.createSession(alice, "目录兜底").id();
        F.agent.ask(freshId, "有哪些指标", alice);
        assertThat(F.events.after(freshId, 0).get(2).payload().toString())
                .contains("交易渠道日汇总", "GMV")
                .doesNotContain("没有找到");

        F.agent.ask(freshId, "GMV怎么计算", alice);
        long afterDef = F.events.after(freshId, 0).size();
        F.agent.ask(freshId, "有哪些指标", alice);
        assertThat(F.events.after(freshId, afterDef).get(2).payload().toString())
                .contains("交易渠道日汇总", "库存日快照");

        long afterList = F.events.after(freshId, 0).size();
        F.agent.ask(freshId, "不存在的指标是什么", alice);
        var missing = F.events.after(freshId, afterList).get(2).payload();
        assertThat(missing.get("text").toString()).contains("没有找到");
        assertThat(missing).doesNotContainKey("metric");

        var pinnedId = F.agent.createSession(alice, "限定维度").id();
        F.agent.ask(
                pinnedId,
                "可以按哪些维度分析",
                alice,
                new AgentService.Ask(false, null, List.of("ds_trade")));
        assertThat(F.events.after(pinnedId, 0).get(2).payload().toString()).contains("渠道");

        var guest = DemoModel.guest("guest");
        var guestId = F.agent.createSession(guest, "访客口径").id();
        F.agent.ask(guestId, "有哪些可用的数据集", guest);
        long afterGuestList = F.events.after(guestId, 0).size();
        F.agent.ask(guestId, "GMV是什么", guest);
        assertThat(F.events.after(guestId, afterGuestList).get(2).payload().get("text").toString())
                .contains("没有找到")
                .doesNotContain("支付金额");
    }

    @Test
    void discoveryFallbackResolvesPronounReferenceToFocusedMetric() {
        var seen = new java.util.ArrayList<String>();
        var fixture =
                new AgentFixture(
                        new QuestionParser() {
                            @Override
                            public ParseOutcome parse(String q, SemanticModel model, Scope scope) {
                                throw new AssertionError("目录发现不能进入查询");
                            }

                            @Override
                            public List<String> recommend(
                                    String text, SemanticModel model, Scope scope, String modelId) {
                                seen.add(text);
                                return "GMV".equals(text) ? List.of("order_cnt") : List.of();
                            }
                        });
        var id = fixture.agent.createSession(alice, "指代推荐").id();
        fixture.agent.ask(id, "GMV怎么计算", alice);
        long afterDef = fixture.events.after(id, 0).size();
        fixture.agent.ask(id, "它有哪些相关指标", alice);

        assertThat(seen).containsExactly("GMV");
        assertThat(fixture.events.after(id, afterDef).get(2).payload().toString())
                .contains("建议先了解", "订单数");
    }

    @Test
    void contextualFollowUpBeatsRecommendationBasedDiscovery() {
        var rules = new io.staffos.agent.nlq.RuleBasedQuestionParser(() -> AgentFixture.ANCHOR);
        var fixture =
                new AgentFixture(
                        new QuestionParser() {
                            @Override
                            public ParseOutcome parse(
                                    String q,
                                    SemanticModel model,
                                    Scope scope,
                                    io.staffos.agent.nlq.Turn turn) {
                                return rules.parse(q, model, scope, turn);
                            }

                            @Override
                            public ParseOutcome parse(String q, SemanticModel model, Scope scope) {
                                return rules.parse(q, model, scope);
                            }

                            @Override
                            public List<String> recommend(
                                    String text, SemanticModel model, Scope scope, String modelId) {
                                return List.of("gmv");
                            }
                        });
        var id = fixture.agent.createSession(alice, "追问优先").id();
        fixture.agent.ask(id, "上周GMV", alice);
        long afterFirst = fixture.events.after(id, 0).size();
        fixture.agent.ask(id, "不分工作日", alice);

        var second = fixture.events.after(id, afterFirst);
        assertThat(second.get(1).payload()).containsEntry("intent", "QUERY");
        assertThat(second).extracting(SessionEvent::type).doesNotContain(EventType.DIALOGUE);
    }

    @Test
    void discoveryFallbackListsAllDatasetsEvenWhenRecommendationsExist() {
        var fixture =
                new AgentFixture(
                        new QuestionParser() {
                            @Override
                            public ParseOutcome parse(String q, SemanticModel model, Scope scope) {
                                throw new AssertionError("目录发现不能进入查询");
                            }

                            @Override
                            public List<String> recommend(
                                    String text, SemanticModel model, Scope scope, String modelId) {
                                return List.of("gmv");
                            }
                        });
        var id = fixture.agent.createSession(alice, "全部数据集").id();
        fixture.agent.ask(id, "有哪些数据集", alice);
        assertThat(fixture.events.after(id, 0).get(2).payload().toString())
                .contains("交易渠道日汇总", "库存日快照");
    }
}
