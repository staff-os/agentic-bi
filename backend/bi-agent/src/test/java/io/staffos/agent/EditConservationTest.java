package io.staffos.agent;

import static org.assertj.core.api.Assertions.assertThat;

import io.staffos.agent.nlq.Extra;
import io.staffos.agent.nlq.LlmQuestionParser;
import io.staffos.agent.nlq.ParseOutcome;
import io.staffos.agent.nlq.QuestionFrame;
import io.staffos.agent.nlq.RuleBasedQuestionParser;
import io.staffos.agent.nlq.Turn;
import io.staffos.common.Scope;
import io.staffos.query.demo.DemoModel;
import io.staffos.query.protocol.FilterNode;
import io.staffos.query.protocol.SemanticQuery;
import io.staffos.query.protocol.TimeSpec;
import io.staffos.semantic.model.SemanticModel;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.dataformat.yaml.YAMLMapper;

/** 条件守恒：追问、改写和选择数据集时，没有提到的条件保持不变，连带去掉的条件必须告诉用户。 */
class EditConservationTest {
    private static final AgentFixture F = new AgentFixture(null, AgentFixture.holidays(2025, 2026));
    private static final RuleBasedQuestionParser RULES = new RuleBasedQuestionParser(F.queries);
    private static final Scope SAM = DemoModel.steward("sam");
    private static final SemanticModel MODEL = F.semantics.current(SAM);
    private static final JsonMapper JSON = new JsonMapper();
    private static final Path QUESTIONS =
            Path.of("../bi-app/src/test/resources/eval/questions.yaml");

    /** 上一轮的问法，合起来覆盖追问帧的每个组成部分。 */
    private static final List<String> BASES =
            List.of(
                    "上周各渠道GMV",
                    "上周华东各渠道GMV前3名",
                    "上周GMV最低的3个渠道",
                    "上周除了直播的GMV",
                    "上周工作日各渠道GMV",
                    "近8周GMV周趋势",
                    "上周各渠道GMV环比",
                    "上周各渠道GMV环比下降超过5%的渠道",
                    "上周GMV超过1000的渠道",
                    "上周各渠道GMV占比",
                    "上周华东或者直播的GMV",
                    "哪些渠道GMV连续3周下降",
                    "上周各渠道退款金额占GMV的比例",
                    "上周GMV和订单数",
                    "上周日均GMV",
                    "上周GMV环比增长最快的渠道前3名");

    /**
     * 一句追问。
     *
     * @param says 明确要改的部分
     * @param implies 随之调整的部分，不再成立时移除说明里必须写明
     */
    private record Ask(String text, Set<String> says, Set<String> implies) {}

    private static final List<Ask> ASKS =
            List.of(
                    new Ask("那华南呢", Set.of("filters"), Set.of()),
                    new Ask(
                            "只看搜索",
                            Set.of("filters"),
                            Set.of("excluded", "dimensions", "calc", "thresholds")),
                    new Ask(
                            "换成订单数",
                            Set.of("metrics"),
                            Set.of("thresholds", "calc", "extra.detail")),
                    // 对比期按新时间重新确定，例如周环比换成月环比。
                    new Ask("看本月", Set.of("dates", "range", "n"), Set.of("compare")),
                    new Ask("按省份拆开", Set.of("dimensions"), Set.of("extra.detail")),
                    new Ask("看同比", Set.of("compare"), Set.of("calc", "extra.detail")),
                    new Ask("不对比", Set.of("compare"), Set.of("thresholds", "top", "by")),
                    // 「从低到高」加上「前2名」就是取最低的两名，方向改由 ascending 表示。
                    new Ask("前2名", Set.of("top"), Set.of("extra.sorted", "ascending")));

    /** 各部分在移除说明里的写法。 */
    private static final Map<String, String> LABELS =
            Map.of(
                    "dimensions", "拆分",
                    "excluded", "不含",
                    "calc", "占比|日均|除以",
                    "thresholds", "超过|增长最多",
                    "top", "前3名",
                    "by", "增长最多",
                    "extra.detail", "明细",
                    "extra.sorted", "在前");

    /** 显示用的说明每轮重写，截止日期随时间重算，都不是用户说的条件。 */
    private static final Set<String> REWRITTEN = Set.of("understood", "extra.cutoffPeriod");

    /** 追问帧或附加要求新增组成部分时，必须有一种上一轮问法用到它，并确认追问后还在。 */
    @Test
    void aFollowUpChangesOnlyWhatItSays() throws Exception {
        var kept = new TreeSet<String>();
        var wrong = new ArrayList<String>();
        for (var base : previous().entrySet()) {
            var before = parts(base.getValue());
            for (Ask ask : ASKS) {
                // 说不清时可以追问，但不能悄悄去掉条件后继续查询。
                if (!(RULES.parse(ask.text(), MODEL, SAM, new Turn(base.getValue(), null))
                        instanceof ParseOutcome.Understood next)) {
                    continue;
                }
                var after = parts(next.frame());
                var silent = new TreeSet<String>();
                before.forEach((name, value) -> {
                    if (Objects.equals(value, after.get(name))) {
                        if (!blank(value)) {
                            kept.add(name);
                        }
                    } else if (!REWRITTEN.contains(name)
                            && !ask.says().contains(name)
                            && !(ask.implies().contains(name)
                                    && told(next, name, after.get(name)))) {
                        silent.add(name);
                    }
                });
                if (!silent.isEmpty()) {
                    wrong.add(base.getKey() + " → " + ask.text() + "：" + silent);
                }
            }
        }
        assertThat(wrong).isEmpty();
        var all = new TreeSet<>(before().keySet());
        all.removeAll(REWRITTEN);
        kept.removeAll(REWRITTEN);
        assertThat(kept)
                .as("新组成部分须在 BASES 或 previous() 中补上用到它的上一轮问法")
                .containsExactlyInAnyOrderElementsOf(all);
    }

    /** 换成新值时会列在新条件里，整项去掉时必须点名。 */
    private static boolean told(ParseOutcome.Understood next, String part, Object after) {
        return !blank(after)
                || next.followUp() != null
                        && next.followUp().removed().stream()
                                .anyMatch(
                                        label -> label.matches(".*(?:" + LABELS.get(part) + ").*"));
    }

    private static Map<String, Object> before() throws Exception {
        return parts(frame("上周GMV"));
    }

    /** 演示数据没有逐条数值条件、明细和纯排序的问法，直接补到追问帧上。 */
    private static Map<String, QuestionFrame> previous() {
        var out = new LinkedHashMap<String, QuestionFrame>();
        BASES.forEach(text -> out.put(text, frame(text)));
        var limit = new Extra.RowLimit("amount", "金额", "订单", "gt", BigDecimal.TEN, "元");
        out.put("逐条条件", with("上周各渠道GMV", new Extra(false, List.of(limit), null, null, null, null)));
        out.put("从低到高", with("上周各渠道GMV", new Extra(false, List.of(), null, null, null, "lowest")));
        out.put(
                "明细",
                with(
                        "上周GMV",
                        new Extra(
                                false,
                                List.of(),
                                null,
                                new Extra.Detail(List.of("channel"), "gmv"),
                                null,
                                null)));
        return out;
    }

    private static QuestionFrame frame(String text) {
        return understood(text).frame();
    }

    private static ParseOutcome.Understood understood(String text) {
        var parsed = RULES.parse(text, MODEL, SAM);
        assertThat(parsed).as(text).isInstanceOf(ParseOutcome.Understood.class);
        return (ParseOutcome.Understood) parsed;
    }

    private static QuestionFrame with(String text, Extra extra) {
        var f = frame(text);
        return new QuestionFrame(
                f.metrics(),
                f.dimensions(),
                f.filters(),
                f.excluded(),
                f.thresholds(),
                f.dates(),
                f.range(),
                f.n(),
                f.grain(),
                f.compare(),
                f.calc(),
                f.top(),
                f.ascending(),
                f.by(),
                f.understood(),
                extra);
    }

    /** 各组成部分的取值，附加要求和时间条件展开到下一层。 */
    private static Map<String, Object> parts(Record from) throws Exception {
        var out = new TreeMap<String, Object>();
        for (var part : from.getClass().getRecordComponents()) {
            Object value = part.getAccessor().invoke(from);
            if (value instanceof Extra || value instanceof TimeSpec) {
                parts((Record) value)
                        .forEach((name, inner) -> out.put(part.getName() + "." + name, inner));
            } else {
                out.put(part.getName(), value);
            }
        }
        return out;
    }

    private static boolean blank(Object value) {
        return value == null
                || Boolean.FALSE.equals(value)
                || value instanceof List<?> list && list.isEmpty()
                || value instanceof Map<?, ?> map && map.isEmpty();
    }

    /** 直接改写查询时没有移除说明，因此除了说到的部分，其余必须完全相同，否则不改。 */
    private static final Map<String, Set<String>> EDITS =
            Map.of(
                    "只看华南", Set.of("filters"),
                    "只看渠道为搜索", Set.of("filters"),
                    "改为上月", Set.of("time.range", "time.compare"),
                    "再按省份分组", Set.of("dimensions"),
                    "同比", Set.of("time.compare"),
                    "取消排名", Set.of("limit", "orderBy"),
                    "前2名", Set.of("limit", "orderBy"),
                    "从低到高", Set.of("orderBy"),
                    "指标改成订单数", Set.of("metrics"));

    @Test
    void aQueryEditChangesOnlyWhatItSays() throws Exception {
        var applied = new TreeMap<String, Integer>();
        var kept = new TreeSet<String>();
        var wrong = new ArrayList<String>();
        for (String text : BASES) {
            var base = understood(text).query();
            var metric = base.metrics().getFirst().metric();
            var ds = MODEL.dataset(MODEL.datasetsOf(metric).getFirst()).orElseThrow();
            var before = parts(base);
            for (var edit : EDITS.entrySet()) {
                var next = new QueryEdits(base, ds, MODEL, F.queries, SAM).apply(edit.getKey());
                if (next == null) {
                    continue;
                }
                applied.merge(edit.getKey(), 1, Integer::sum);
                var after = parts(next);
                before.forEach((name, value) -> {
                    if (!Objects.equals(value, after.get(name))) {
                        if (!edit.getValue().contains(name)) {
                            wrong.add(text + " → " + edit.getKey() + "：" + name);
                        }
                    } else if (!blank(value)) {
                        kept.add(name);
                    }
                });
                var field = edit.getKey().contains("华南") ? "area" : "channel";
                if (!leaves(next).containsAll(others(base, field))) {
                    wrong.add(text + " → " + edit.getKey() + "：其他字段的筛选");
                }
            }
        }
        assertThat(wrong).isEmpty();
        // 全部拒绝改写时，没有遗漏不说明问题。
        assertThat(applied)
                .containsOnlyKeys(EDITS.keySet())
                .allSatisfy((name, count) -> assertThat(count).as(name).isGreaterThan(1));
        assertThat(kept)
                .contains(
                        "metrics",
                        "derived",
                        "dimensions",
                        "filters",
                        "having",
                        "orderBy",
                        "limit",
                        "time.range",
                        "time.grain",
                        "time.compare",
                        "time.days");
    }

    /** 先从低到高排再取前几名，仍然取最低的几名。 */
    @Test
    void takingTheTopKeepsTheDirectionSaidBefore() {
        var ds = MODEL.dataset("ds_trade").orElseThrow();
        var lowest = List.of(new SemanticQuery.OrderBy("gmv", false));
        var base = understood("上周各渠道GMV").query().edit().orderBy(lowest).build();
        assertThat(new QueryEdits(base, ds, MODEL, F.queries, SAM).apply("前2名"))
                .isEqualTo(base.withLimit(2));
    }

    /** 换时间的同时说「前2名」，不能把最低的换成最高的。说了方向或换了指标时以新的为准。 */
    @ParameterizedTest
    @CsvSource({
        "上周GMV最低的3个渠道, 本月前2名, true",
        "上周GMV最低的3个渠道, 前2名, true",
        "上周GMV最低的3个渠道, 本月最高的2个, false",
        "上周GMV最低的3个渠道, 从高到低前2名, false",
        "上周GMV最低的3个渠道, 本月从高到低的前2名, false",
        "上周GMV最低的3个渠道, 本月降序前2名, false",
        "上周GMV最低的3个渠道, 本月从低到高前2名, true",
        "上周GMV最高的3个渠道, 本月从低到高前2名, true",
        "上周GMV最低的3个渠道, 本月订单数前2名, false",
        "上周GMV最高的3个渠道, 本月前2名, false"
    })
    void aNewPeriodKeepsTheEndOfTheRanking(String first, String text, boolean lowest) {
        var next =
                (ParseOutcome.Understood)
                        RULES.parse(text, MODEL, SAM, new Turn(frame(first), null));
        assertThat(next.query().limit()).isEqualTo(2);
        assertThat(next.query().orderBy().getFirst().desc()).isEqualTo(!lowest);
    }

    private static List<FilterNode> leaves(SemanticQuery q) {
        return q.filters() == null ? List.of() : q.filters().leaves();
    }

    private static List<FilterNode> others(SemanticQuery q, String field) {
        return leaves(q).stream().filter(leaf -> !field.equals(leaf.field())).toList();
    }

    /** 模型只能补充追问中说到的指标、分组和排名，不能借改写去掉或替换已有条件。 */
    @ParameterizedTest
    @CsvSource({"上周工作日GMV,那华南呢", "上周除了直播的GMV,那华南呢", "上周华东GMV,看同比", "上周日均GMV,那华南呢"})
    void aModelNeverRewritesConditionsOfAFollowUp(String first, String text) {
        var turn = new Turn(frame(first), null);
        var ruled = (ParseOutcome.Understood) RULES.parse(text, MODEL, SAM, turn);
        var asked = new int[1];
        for (String change :
                List.of(
                        "去掉大区筛选", "去掉渠道筛选", "看本月", "不对比", "看环比", "只看直播", "换成订单数", "前3名", "只看休息日",
                        "不限工作日", "占比", "近8周趋势")) {
            var got =
                    new LlmQuestionParser(
                                    (system, user) -> {
                                        asked[0]++;
                                        return JSON.writeValueAsString(Map.of("change", change));
                                    },
                                    F.queries,
                                    RULES)
                            .parse(text, MODEL, SAM, turn);
            assertThat(got)
                    .as(change)
                    .isInstanceOfSatisfying(
                            ParseOutcome.Understood.class,
                            u -> assertThat(u.query()).isEqualTo(ruled.query()));
        }
        // 没有询问模型时，结果不变不说明问题。
        assertThat(asked[0]).isEqualTo(12);
    }

    /** 选择数据集时可能重新解析整句，只能补回漏掉的条件，不能再丢条件。 */
    @Test
    void choosingADatasetNeverLosesACondition() throws Exception {
        JsonNode root = YAMLMapper.builder().build().readTree(Files.readString(QUESTIONS));
        var texts = new ArrayList<>(BASES);
        texts.add("上周各渠道GMV从低到高");
        for (JsonNode item : root.get("questions")) {
            if (!item.has("after") && !item.has("as") && !item.has("limit") && !item.has("model")) {
                texts.add(item.get("q").asString());
            }
        }
        var picker = new DatasetPicker(F.queries);
        var wrong = new ArrayList<String>();
        int same = 0;
        int partial = 0;
        for (String text : texts) {
            if (!(RULES.parse(text, MODEL, SAM) instanceof ParseOutcome.Understood full)
                    || full.source().startsWith("verified:")) {
                continue;
            }
            var metric = full.query().metrics().getFirst().metric();
            var outcomes =
                    List.of(
                            picker.checked(text, full, MODEL, SAM, Turn.NEW, true),
                            picker.pinned(
                                    text, full, MODEL, SAM, Turn.NEW, MODEL.datasetsOf(metric)),
                            DatasetPicker.ordered("从低到高", full),
                            OutputRequirements.metricOrder(text, full, MODEL));
            for (var outcome : outcomes) {
                if (outcome instanceof ParseOutcome.Understood got) {
                    same++;
                    worse(full.query(), full.query(), got.query())
                            .forEach(name -> wrong.add(text + "：" + name));
                }
            }
            for (var dropped : QuestionConservationTest.drops(full.query()).entrySet()) {
                var read = new ParseOutcome.Understood(dropped.getValue(), full.frame(), "model");
                if (picker.checked(text, read, MODEL, SAM, Turn.NEW, true)
                        instanceof ParseOutcome.Understood got) {
                    partial++;
                    worse(full.query(), dropped.getValue(), got.query())
                            .forEach(name ->
                                    wrong.add(text + "（缺" + dropped.getKey() + "）：" + name));
                }
            }
        }
        assertThat(wrong).isEmpty();
        assertThat(same).isGreaterThan(500);
        assertThat(partial).isGreaterThan(100);
    }

    /** 时间改写成实际起止日期，「上周」和对应的日期范围视为相同。 */
    private static SemanticQuery dated(SemanticQuery q) {
        var time = q.time();
        var range = time == null ? null : time.range();
        if (time == null || range == null || range.relative() == null) {
            return q;
        }
        var days = F.time.resolve(new TimeSpec(null, null, range, List.of(), null, null));
        return q.withTime(
                time.edit().range(TimeSpec.TimeRange.absolute(days.start(), days.end())).build());
    }

    /** 列出既不同于输入、也不同于完整查询的部分。排序和数据集只允许补上，指标只允许换顺序。 */
    private static List<String> worse(SemanticQuery full, SemanticQuery input, SemanticQuery got)
            throws Exception {
        var expected = parts(dated(full));
        var given = parts(dated(input));
        var out = new ArrayList<String>();
        var actual = parts(dated(got));
        // 整个时间条件消失时，它的各个部分只出现在输入里。
        var names = new TreeSet<>(given.keySet());
        names.addAll(actual.keySet());
        for (String name : names) {
            var value = actual.get(name);
            boolean added = Set.of("orderBy", "dataset").contains(name) && blank(given.get(name));
            boolean reordered =
                    name.equals("metrics")
                            && Set.copyOf(got.metrics()).equals(Set.copyOf(input.metrics()));
            if (!Objects.equals(value, given.get(name))
                    && !Objects.equals(value, expected.get(name))
                    && !added
                    && !reordered) {
                out.add(name + " " + given.get(name) + " → " + value);
            }
        }
        return out;
    }
}
