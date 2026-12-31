package io.staffos.agent.nlq;

import static org.assertj.core.api.Assertions.assertThat;

import io.staffos.common.Scope;
import io.staffos.query.demo.DemoModel;
import io.staffos.query.protocol.FilterNode;
import io.staffos.query.protocol.SemanticQuery;
import io.staffos.semantic.model.Aggregation;
import io.staffos.semantic.model.Dataset;
import io.staffos.semantic.model.Dataset.DatasetField;
import io.staffos.semantic.model.Dimension;
import io.staffos.semantic.model.Dimension.DimensionValue;
import io.staffos.semantic.model.Enums.Additivity;
import io.staffos.semantic.model.Enums.AggFunction;
import io.staffos.semantic.model.Enums.CaliberStatus;
import io.staffos.semantic.model.Enums.DatasetType;
import io.staffos.semantic.model.Enums.DimensionType;
import io.staffos.semantic.model.Enums.MetricType;
import io.staffos.semantic.model.Enums.Polarity;
import io.staffos.semantic.model.Enums.SemanticType;
import io.staffos.semantic.model.Metric;
import io.staffos.semantic.model.MetricCaliber;
import io.staffos.semantic.model.SemanticModel;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/** 单表识别的常见问法。问句和数据均为自拟，不取自公开题。 */
class TableWordingTest {
    private static final Scope WHO = DemoModel.admin("ada");
    private static final String TOOLS = "tools";
    private static final String VISITS = "visits";

    /** 器材台账：有数量、单价和日期三类数值列。巡检登记：没有数值列，只能计数。 */
    private static final SemanticModel MODEL = model();

    private static SemanticModel model() {
        var base = DemoModel.load(LocalDate.of(2026, 12, 15)).toBuilder();
        table(
                base,
                TOOLS,
                "器材台账",
                List.of(
                        "器材名称=折叠梯,投影幕布,绝缘手套,应急灯(壁挂)",
                        "品牌=晨峰,美的",
                        "供货单位=启东市明川机电有限公司,南岭仓储有限责任公司,同兴有限公司,同兴集团",
                        "使用科室=后勤科,电工班",
                        "规格=500ml,2米",
                        "数量",
                        "单价(元)",
                        "维保成本",
                        "购置日期"));
        table(
                base,
                VISITS,
                "巡检登记",
                List.of("站点名称=北岭站,河西站", "巡检单位=宏远安检所,青禾安检所", "巡检结论=合格,待整改", "巡检日期=2026-03-02"));
        return base.build();
    }

    private static void table(
            SemanticModel.Builder out, String key, String name, List<String> columns) {
        List<DatasetField> fields = new ArrayList<>();
        for (int i = 0; i < columns.size(); i++) {
            String[] column = columns.get(i).split("=", 2);
            String field = key + "_" + i;
            boolean number = column.length == 1;
            fields.add(
                    new DatasetField(
                            field,
                            "t." + field,
                            number ? "decimal" : "varchar",
                            number ? SemanticType.MEASURE : SemanticType.DIMENSION,
                            0,
                            number ? null : field,
                            column[0],
                            List.of(),
                            List.of()));
            if (!number) {
                var values =
                        List.of(column[1].split(",")).stream()
                                .map(v -> new DimensionValue(v, List.of()))
                                .toList();
                out.putDimension(
                        new Dimension(
                                field,
                                column[0],
                                List.of(),
                                "trade",
                                DimensionType.NORMAL,
                                null,
                                values));
            }
            for (var fn :
                    number
                            ? List.of(
                                    AggFunction.SUM,
                                    AggFunction.AVG,
                                    AggFunction.MAX,
                                    AggFunction.MIN)
                            : List.of(AggFunction.COUNT)) {
                String metric = column[0] + "/" + fn.name().toLowerCase(Locale.ROOT);
                String label =
                        switch (fn) {
                            case AVG -> "平均" + column[0];
                            case MAX -> "最大" + column[0];
                            case MIN -> "最小" + column[0];
                            case COUNT -> column[0] + "数量";
                            default -> column[0];
                        };
                out.putMetric(
                        new Metric(
                                metric,
                                label,
                                List.of(),
                                "",
                                "trade",
                                MetricType.ATOMIC,
                                "",
                                "number",
                                Polarity.NEUTRAL,
                                metric + "@v1",
                                "ada",
                                List.of(),
                                null));
                out.putCaliber(
                        new MetricCaliber(
                                metric + "@v1",
                                metric,
                                1,
                                key,
                                new Aggregation(fn, field),
                                null,
                                null,
                                List.of(),
                                "",
                                Additivity.ADDITIVE,
                                "",
                                null,
                                null,
                                CaliberStatus.ACTIVE,
                                "ada",
                                null,
                                null,
                                null,
                                null));
            }
        }
        out.putDataset(
                new Dataset(
                        key,
                        name,
                        "trade",
                        DatasetType.SINGLE_TABLE,
                        "一行一条",
                        "warehouse",
                        key,
                        "t",
                        List.of(),
                        "",
                        "",
                        fields,
                        null,
                        null,
                        List.of()));
    }

    private static ParseOutcome ask(String question, String table) {
        var ruled = new ParseOutcome.Clarify("", "append", question, List.of());
        return TableIntent.check(question, MODEL, WHO, Turn.NEW, List.of(table), ruled);
    }

    /** 写成「指标 | 条件」，条件按列名排列。 */
    private static String read(String question, String table) {
        var outcome = ask(question, table);
        if (!(outcome instanceof ParseOutcome.Understood u)) {
            return "未回答：" + ((ParseOutcome.Clarify) outcome).reason();
        }
        var q = u.query();
        FilterNode where = q.filters();
        String filters =
                where == null
                        ? ""
                        : where.leaves().stream()
                                .map(f ->
                                        name(String.valueOf(f.field()))
                                                + " "
                                                + f.op()
                                                + " "
                                                + f.value())
                                .sorted()
                                .collect(Collectors.joining(where.or() == null ? "；" : " 或 "));
        return q.metrics().getFirst().metric() + (q.detailRows() ? "（明细）" : "") + " | " + filters;
    }

    @ParameterizedTest
    @ValueSource(strings = {"前天折叠梯的维保成本", "大前天后勤科的单价", "昨日北岭站的巡检结论"})
    void unboundDayCannotBecomeTimelessDetails(String text) {
        assertThat(ask(text, text.contains("站") ? VISITS : TOOLS))
                .isInstanceOf(ParseOutcome.Clarify.class);
    }

    private static String name(String field) {
        return MODEL.datasets().stream()
                .flatMap(d -> d.fields().stream())
                .filter(f -> f.key().equals(field))
                .findFirst()
                .orElseThrow()
                .description();
    }

    @ParameterizedTest
    @CsvSource(
            delimiter = '|',
            quoteCharacter = '`',
            value = {
                "仓库里现在有几把折叠梯|未回答：VALUE",
                "现在有几把折叠梯|数量/sum ; 器材名称 eq 折叠梯",
                "后勤科要买多少双绝缘手套|数量/sum ; 使用科室 eq 后勤科；器材名称 eq 绝缘手套",
                "折叠梯多少钱一把|单价(元)/sum（明细） ; 器材名称 eq 折叠梯",
                "绝缘手套是什么时候买的|购置日期/sum（明细） ; 器材名称 eq 绝缘手套",
            })
    void readsTheColumnTheQuestionIsAbout(String question, String expected) {
        assertThat(read(question, TOOLS)).isEqualTo(expected.replace(" ; ", " | "));
    }

    @ParameterizedTest
    @CsvSource(
            delimiter = '|',
            value = {
                "有几种器材是后勤科使用的|器材名称/count ; 使用科室 eq 后勤科",
                "使用科室是电工班的器材有多少种|器材名称/count ; 使用科室 eq 电工班",
                "有多少家供货单位的品牌是晨峰|供货单位/count ; 品牌 eq 晨峰",
            })
    void countsTheNamedObjectNotTheFilteredColumn(String question, String expected) {
        assertThat(read(question, TOOLS)).isEqualTo(expected.replace(" ; ", " | "));
    }

    @Test
    void doesNotSumQuantitiesOfUnnamedThings() {
        assertThat(read("使用科室是后勤科的有几个", TOOLS)).isEqualTo("未回答：AGGREGATION");
    }

    @Test
    void countsInTablesWithoutNumbers() {
        assertThat(read("巡检结论为合格的站点一共有几个", VISITS)).isEqualTo("站点名称/count | 巡检结论 eq 合格");
        assertThat(read("巡检结论为待整改或者巡检单位是宏远安检所的站点有几个", VISITS))
                .isEqualTo("站点名称/count | 巡检单位 eq 宏远安检所 或 巡检结论 eq 待整改");
    }

    @Test
    void aMatchingCountOfConditionsDoesNotExcuseWrongColumnsOperatorsOrValues() {
        String text = "数量大于8且维保成本低于15";
        var vocabulary =
                TableVocabulary.build(MODEL, MODEL.dataset(TOOLS).orElseThrow(), WHO, true);
        var constraints = TableReasoner.constraints(text, List.of());
        assertThat(constraints).hasSize(2);
        var context = new TableReasoner.Context(text, text, vocabulary, List.of(), constraints);
        var original = FilterNode.leaf("tools_5", "gt", 8);
        var cost = FilterNode.leaf("tools_7", "lt", 15);
        TableExecutionCheck.verifyThresholds(context, thresholds(original, cost));
        var alternate = text.replace("且", "或");
        var or =
                new TableReasoner.Context(
                        alternate,
                        alternate,
                        vocabulary,
                        List.of(),
                        TableReasoner.constraints(alternate, List.of()));
        org.assertj.core.api.Assertions.assertThatThrownBy(
                        () -> TableExecutionCheck.verifyThresholds(or, thresholds(original, cost)))
                .isInstanceOf(IllegalArgumentException.class);
        for (var other :
                List.of(
                        FilterNode.leaf("tools_6", "lt", 15),
                        FilterNode.leaf("tools_7", "gt", 15),
                        FilterNode.leaf("tools_7", "lt", 16),
                        original)) {
            org.assertj.core.api.Assertions.assertThatThrownBy(() ->
                            TableExecutionCheck.verifyThresholds(
                                    context, thresholds(original, other)))
                    .isInstanceOf(IllegalArgumentException.class);
        }
    }

    private static SemanticQuery thresholds(FilterNode first, FilterNode second) {
        return new SemanticQuery(
                SemanticQuery.VERSION,
                TOOLS,
                List.of(),
                List.of(),
                List.of(),
                FilterNode.and(List.of(first, second)),
                null,
                null,
                List.of(),
                null,
                null);
    }

    @Test
    void joinsConditionsOnDifferentColumns() {
        assertThat(read("品牌是晨峰并且使用科室是后勤科的器材有几种", TOOLS))
                .isEqualTo("器材名称/count | 使用科室 eq 后勤科；品牌 eq 晨峰");
        assertThat(read("数量超过了20件或者使用科室为电工班的器材有几种", TOOLS))
                .isEqualTo("器材名称/count | 使用科室 eq 电工班 或 数量 gt 20");
        // 「或」和「且」混用时有多种理解。
        assertThat(read("品牌是晨峰或者使用科室是后勤科并且数量大于20的器材有几种", TOOLS)).startsWith("未回答");
    }

    @Test
    void matchesNamesWrittenSlightlyDifferently() {
        assertThat(read("启东明川机电公司的单价是多少", TOOLS)).isEqualTo("单价(元)/sum（明细） | 供货单位 eq 启东市明川机电有限公司");
        assertThat(read("规格是500毫升的单价是多少", TOOLS)).isEqualTo("单价(元)/sum（明细） | 规格 eq 500ml");
        assertThat(read("南岭仓储的数量是多少", TOOLS)).isEqualTo("数量/sum（明细） | 供货单位 eq 南岭仓储有限责任公司");
        // 两家单位的简称都是同兴，不能替用户选定。
        assertThat(read("同兴的单价是多少", TOOLS)).startsWith("未回答");
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "长河牌折叠梯的单价是多少",
                "西山库区折叠梯的数量是多少",
                "美的折叠梯的单价是多少",
                "未验收的折叠梯有几把",
                "折叠梯和人字梯的数量是多少",
                "后勤科新折叠梯的单价",
            })
    void asksAboutWordsItDidNotRead(String question) {
        var outcome = ask(question, TOOLS);
        assertThat(outcome).as(question).isInstanceOf(ParseOutcome.Clarify.class);
        assertThat(((ParseOutcome.Clarify) outcome).reason()).as(question).isNotNull();
    }

    @Test
    void namesTheWordItDidNotRead() {
        var outcome = (ParseOutcome.Clarify) ask("西山库区折叠梯的数量是多少", TOOLS);
        assertThat(outcome.question()).contains("西山库区").doesNotContain("折叠梯");
        assertThat(outcome.reason()).isEqualTo(Unclear.VALUE);
    }

    @Test
    void theDatasetsOwnNameIsNotACondition() {
        assertThat(read("器材台账里折叠梯的数量是多少", TOOLS)).isEqualTo("数量/sum（明细） | 器材名称 eq 折叠梯");
    }

    @Test
    void refusesTwoQuestionsAtOnce() {
        assertThat(read("折叠梯的维保成本是多少钱", TOOLS)).isEqualTo("维保成本/sum（明细） | 器材名称 eq 折叠梯");
        assertThat(read("折叠梯的数量是多少，多少钱", TOOLS)).isEqualTo("未回答：SEVERAL");
    }

    @Test
    void doesNotAcceptMisreadGeneralResults() {
        // 常规解析把用来筛选的科室当成了计数对象。
        var question = "上月使用科室是后勤科的有几个";
        var query =
                new SemanticQuery(
                        SemanticQuery.VERSION,
                        null,
                        List.of(SemanticQuery.MetricRef.of("使用科室/count")),
                        List.of(),
                        List.of(),
                        FilterNode.leaf(TOOLS + "_3", "eq", "后勤科"),
                        null,
                        null,
                        List.of(),
                        null,
                        null);
        var general =
                new ParseOutcome.Understood(
                        query, QuestionFrame.fromQuery(query, List.of()), "rule");
        assertThat(TableIntent.check(question, MODEL, WHO, Turn.NEW, List.of(TOOLS), general))
                .isInstanceOf(ParseOutcome.Clarify.class);
    }
}
