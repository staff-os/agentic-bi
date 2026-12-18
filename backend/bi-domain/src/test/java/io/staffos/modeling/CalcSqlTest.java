package io.staffos.modeling;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.staffos.modeling.CalcExpression.CalcError;
import io.staffos.modeling.DatasetSpec.Calc;
import io.staffos.modeling.DatasetSpec.FieldSpec;
import io.staffos.modeling.DatasetSpec.Group;
import io.staffos.modeling.DatasetSpec.JoinSpec;
import io.staffos.modeling.DatasetSpec.KeyPair;
import io.staffos.modeling.DatasetSpec.TableRef;
import io.staffos.semantic.model.Dataset;
import io.staffos.semantic.model.Enums.JoinType;
import io.staffos.semantic.model.Enums.SemanticType;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class CalcSqlTest {

  private static FieldSpec column(
      String key, String alias, String column, String type, SemanticType role, String name) {
    return new FieldSpec(key, alias, column, type, role, name, "", 0, false, null, false, null);
  }

  private static FieldSpec calc(String key, SemanticType role, String name, Calc calc) {
    return new FieldSpec(key, "f", "", "", role, name, "", 0, false, null, false, calc);
  }

  private static FieldSpec expr(String key, SemanticType role, String expression) {
    return calc(key, role, key, Calc.expression(expression));
  }

  private static final List<FieldSpec> BASE =
      List.of(
          column("dt", "f", "dt", "DATE", SemanticType.TIME, "统计日期"),
          column("pay_amount", "f", "pay_amount", "DECIMAL(18,2)", SemanticType.MEASURE, "支付金额"),
          column("refund_amount", "f", "refund_amount", "DECIMAL", SemanticType.MEASURE, "退款金额"),
          column("channel", "f", "channel", "VARCHAR(16)", SemanticType.DIMENSION, "渠道"),
          column("area", "r", "area", "VARCHAR(8)", SemanticType.DIMENSION, "大区"),
          new FieldSpec(
              "phone",
              "f",
              "buyer_phone",
              "VARCHAR",
              SemanticType.DIMENSION,
              "手机号",
              "",
              3,
              true,
              null,
              true,
              null));

  private static DatasetSpec spec(FieldSpec... extra) {
    List<FieldSpec> fields = new ArrayList<>(BASE);
    fields.addAll(List.of(extra));
    return new DatasetSpec(
        "orders",
        "订单",
        "",
        "trade",
        "warehouse",
        "",
        "",
        new TableRef("fct_order", "f"),
        List.of(
            new JoinSpec(
                "dim_region",
                "r",
                JoinType.LEFT,
                null,
                List.of(new KeyPair("region_code", "region_code")))),
        "dt",
        fields,
        List.of(),
        List.of());
  }

  private static CalcSql.Rendered render(String dialect, FieldSpec f, FieldSpec... others) {
    List<FieldSpec> all = new ArrayList<>(List.of(others));
    all.add(f);
    return CalcSql.render(spec(all.toArray(FieldSpec[]::new)), f, dialect);
  }

  private static String error(FieldSpec f, FieldSpec... others) {
    try {
      render("h2", f, others);
    } catch (CalcError e) {
      return e.describe();
    }
    throw new AssertionError("expected an error");
  }

  @Test
  void arithmeticUsesDisplayNamesOrKeysAndDividesSafely() {
    CalcSql.Rendered r =
        render("h2", expr("net", SemanticType.MEASURE, "[支付金额] - [refund_amount] * 2"));
    assertThat(r.sql()).isEqualTo("(f.pay_amount - (f.refund_amount * 2))");
    assertThat(r.type()).isEqualTo(CalcSql.Type.NUMBER);
    assertThat(r.uses()).containsExactly("f");
    assertThat(r.refs()).containsExactly("pay_amount", "refund_amount");

    assertThat(render("postgres", expr("ratio", SemanticType.MEASURE, "[退款金额] / [支付金额]")).sql())
        .isEqualTo("(CAST(f.refund_amount AS DOUBLE PRECISION) / NULLIF(f.pay_amount, 0))");
    assertThat(render("mysql", expr("ratio", SemanticType.MEASURE, "[退款金额] / [支付金额]")).sql())
        .isEqualTo("(CAST(f.refund_amount AS DECIMAL(38, 10)) / NULLIF(f.pay_amount, 0))");
    assertThat(render("h2", expr("m", SemanticType.MEASURE, "-[支付金额] % 3")).sql())
        .isEqualTo("MOD((-f.pay_amount), NULLIF(3, 0))");
  }

  @Test
  void conditionsFunctionsAndTextAreTranslatedPerDialect() {
    FieldSpec big =
        expr("big", SemanticType.DIMENSION, "IF([支付金额] >= 1000 AND NOT [渠道] IS NULL, '大单', '小单')");
    assertThat(render("h2", big).sql())
        .isEqualTo(
            "CASE WHEN ((f.pay_amount >= 1000) AND (NOT (f.channel IS NULL))) THEN '大单' ELSE '小单' END");

    FieldSpec label = expr("label", SemanticType.DIMENSION, "CONCAT([大区], '-', ROUND([支付金额], 1))");
    assertThat(render("h2", label).sql())
        .isEqualTo("CONCAT(r.area, '-', CAST(ROUND(f.pay_amount, 1) AS VARCHAR))");
    assertThat(render("postgres", label).sql())
        .isEqualTo("CONCAT(r.area, '-', ROUND(f.pay_amount, 1))");
    assertThat(render("mysql", label).sql())
        .isEqualTo("CONCAT(r.area, '-', CAST(ROUND(f.pay_amount, 1) AS CHAR))");
    assertThat(render("h2", label).uses()).containsExactly("r", "f");

    FieldSpec quoted = expr("q", SemanticType.DIMENSION, "CONCAT('It''s', '\\\\x')");
    assertThat(render("h2", quoted).sql()).isEqualTo("CONCAT('It''s', '\\\\x')");
    assertThat(render("mysql", quoted).sql()).isEqualTo("CONCAT('It''s', '\\\\\\\\x')");

    FieldSpec month = expr("mon", SemanticType.DIMENSION, "MONTH([统计日期])");
    assertThat(render("starrocks", month).sql()).isEqualTo("MONTH(f.dt)");
    assertThat(render("postgres", month).sql())
        .isEqualTo("CAST(EXTRACT(MONTH FROM f.dt) AS INTEGER)");

    FieldSpec days = expr("days", SemanticType.MEASURE, "DATEDIFF([统计日期], [统计日期])");
    assertThat(render("h2", days).sql()).isEqualTo("DATEDIFF('DAY', f.dt, f.dt)");
    assertThat(render("mysql", days).sql()).isEqualTo("DATEDIFF(f.dt, f.dt)");
    assertThat(render("postgres", days).sql())
        .isEqualTo("(CAST(f.dt AS DATE) - CAST(f.dt AS DATE))");

    FieldSpec kind =
        expr(
            "kind",
            SemanticType.DIMENSION,
            "CASE WHEN [渠道] IN ('直播', '短视频') THEN '内容' WHEN [渠道] = '搜索' THEN UPPER('s') ELSE NULL END");
    assertThat(render("h2", kind).sql())
        .isEqualTo(
            "CASE WHEN (f.channel IN ('直播', '短视频')) THEN '内容' WHEN (f.channel = '搜索') THEN UPPER('s') ELSE NULL END");
    assertThat(render("mysql", expr("n", SemanticType.MEASURE, "LENGTH([渠道])")).sql())
        .isEqualTo("CHAR_LENGTH(f.channel)");
  }

  @Test
  void booleanDimensionsReadAsYesOrNo() {
    CalcSql.Rendered r = render("h2", expr("refunded", SemanticType.DIMENSION, "[退款金额] > 0"));
    assertThat(r.sql())
        .isEqualTo(
            "CASE WHEN (f.refund_amount > 0) THEN '是' WHEN NOT ((f.refund_amount > 0)) THEN '否' END");
    assertThat(r.type()).isEqualTo(CalcSql.Type.TEXT);
  }

  @Test
  void calculatedFieldsInlineOtherCalculatedFieldsAndInheritSensitivity() {
    FieldSpec net = expr("net", SemanticType.MEASURE, "[支付金额] - [退款金额]");
    FieldSpec half = expr("half", SemanticType.MEASURE, "[net] / 2");
    assertThat(render("h2", half, net).sql())
        .isEqualTo("(CAST(((f.pay_amount - f.refund_amount)) AS DOUBLE PRECISION) / NULLIF(2, 0))");

    CalcSql.Rendered tail = render("h2", expr("tail", SemanticType.DIMENSION, "RIGHT([phone], 4)"));
    assertThat(tail.sensitivity()).isEqualTo(3);
  }

  @Test
  void errorsSayWhereAndWhy() {
    assertThat(error(expr("x", SemanticType.MEASURE, "[支付金融] + 1")))
        .isEqualTo("第 1 个字符：未知字段「支付金融」");
    assertThat(error(expr("x", SemanticType.MEASURE, "SUM([支付金额])"))).contains("聚合请新建指标");
    assertThat(error(expr("x", SemanticType.DIMENSION, "[渠道] + '直播'"))).contains("请用 CONCAT");
    assertThat(error(expr("x", SemanticType.MEASURE, "[渠道]"))).contains("度量字段的结果必须是数字");
    assertThat(error(expr("x", SemanticType.MEASURE, "FOO(1)"))).contains("不支持的函数 FOO");
    assertThat(error(expr("x", SemanticType.MEASURE, "1 +"))).contains("表达式不完整");
    assertThat(error(expr("x", SemanticType.MEASURE, "'abc"))).contains("单引号");
    assertThat(error(expr("x", SemanticType.MEASURE, "IF([渠道] = '直播', 1, '0')"))).contains("类型");

    FieldSpec a = expr("a", SemanticType.MEASURE, "[b] + 1");
    FieldSpec b = expr("b", SemanticType.MEASURE, "[a] + 1");
    assertThat(error(a, b)).contains("循环引用");
    FieldSpec l1 = expr("l1", SemanticType.MEASURE, "[支付金额] + 1");
    FieldSpec l2 = expr("l2", SemanticType.MEASURE, "[l1] + 1");
    FieldSpec l3 = expr("l3", SemanticType.MEASURE, "[l2] + 1");
    FieldSpec l4 = expr("l4", SemanticType.MEASURE, "[l3] + 1");
    assertThat(error(l4, l1, l2, l3)).contains("最多互相引用 3 层");
  }

  @Test
  void groupsByValuesAndByRanges() {
    FieldSpec byValue =
        calc(
            "channel_cat",
            SemanticType.DIMENSION,
            "渠道大类",
            new Calc(
                Calc.GROUP,
                null,
                "channel",
                "values",
                List.of(new Group("内容", List.of("直播", "短视频")), new Group("搜索推荐", List.of("搜索"))),
                List.of(),
                "其他"));
    assertThat(render("h2", byValue).sql())
        .isEqualTo(
            "CASE WHEN f.channel IN ('直播', '短视频') THEN '内容' WHEN f.channel IN ('搜索') THEN '搜索推荐' ELSE '其他' END");

    FieldSpec keep =
        calc(
            "channel_keep",
            SemanticType.DIMENSION,
            "渠道归并",
            new Calc(
                Calc.GROUP,
                null,
                "channel",
                "values",
                List.of(new Group("内容", List.of("直播"))),
                List.of(),
                null));
    assertThat(render("h2", keep).sql())
        .isEqualTo("CASE WHEN f.channel IN ('直播') THEN '内容' ELSE f.channel END");

    FieldSpec bands =
        calc(
            "band",
            SemanticType.DIMENSION,
            "金额分档",
            new Calc(
                Calc.GROUP,
                null,
                "pay_amount",
                "ranges",
                List.of(
                    new Group("小", List.of()),
                    new Group("中", List.of()),
                    new Group("大", List.of())),
                List.of(100.0, 500.0),
                null));
    assertThat(render("h2", bands).sql())
        .isEqualTo(
            "CASE WHEN f.pay_amount IS NULL THEN NULL WHEN f.pay_amount < 100 THEN '小' WHEN f.pay_amount < 500 THEN '中' ELSE '大' END");

    FieldSpec wrong =
        calc(
            "band2",
            SemanticType.DIMENSION,
            "错的分档",
            new Calc(
                Calc.GROUP,
                null,
                "channel",
                "ranges",
                List.of(new Group("a", List.of())),
                List.of(),
                null));
    assertThat(error(wrong)).contains("必须是数字");
  }

  @Test
  void checksEnforceRolesGroupsAndLimits() {
    FieldSpec time = calc("t", SemanticType.TIME, "时间", Calc.expression("[统计日期]"));
    FieldSpec dupValue =
        calc(
            "g",
            SemanticType.DIMENSION,
            "分组",
            new Calc(
                Calc.GROUP,
                null,
                "channel",
                "values",
                List.of(new Group("A", List.of("直播")), new Group("A", List.of("直播"))),
                List.of(),
                "其他"));
    FieldSpec unordered =
        calc(
            "b",
            SemanticType.DIMENSION,
            "分档",
            new Calc(
                Calc.GROUP,
                null,
                "pay_amount",
                "ranges",
                List.of(
                    new Group("x", List.of()),
                    new Group("y", List.of()),
                    new Group("z", List.of())),
                List.of(500.0, 100.0),
                null));
    FieldSpec secret = expr("tail", SemanticType.DIMENSION, "RIGHT([phone], 4)");
    List<Issue> out = new ArrayList<>();
    CalcChecks.check(spec(time, dupValue, unordered, secret), null, "h2", out);

    assertThat(out)
        .extracting(Issue::message)
        .contains(
            "计算字段只能作为维度或度量，不能作为时间字段或标识",
            "分组名称「A」重复",
            "取值「直播」出现在多个分组中",
            "分界点必须从小到大排列且不能重复",
            "引用的字段敏感级别更高，发布后「tail」按级别 3 处理");

    List<FieldSpec> many = new ArrayList<>();
    for (int i = 0; i <= CalcChecks.MAX_FIELDS; i++) {
      many.add(expr("c" + i, SemanticType.MEASURE, "[支付金额] + " + i));
    }
    List<Issue> tooMany = new ArrayList<>();
    CalcChecks.check(spec(many.toArray(FieldSpec[]::new)), null, "h2", tooMany);
    assertThat(tooMany).extracting(Issue::message).contains("每个数据集最多 50 个计算字段（含分组字段）");
  }

  @Test
  void compiledDatasetsCarryTheExpressionAndWhatItReads() {
    DatasetSpec s =
        spec(
            expr("net", SemanticType.MEASURE, "[支付金额] - [退款金额]"),
            expr("area_label", SemanticType.DIMENSION, "CONCAT([大区], '区')"),
            expr("broken", SemanticType.MEASURE, "[nope]"));
    Dataset ds = SpecCompiler.dataset(s, "postgres");

    Dataset.DatasetField net = ds.field("net").orElseThrow();
    assertThat(net.expr()).isEqualTo("(f.pay_amount - f.refund_amount)");
    assertThat(net.calculated()).isTrue();
    assertThat(net.dataType()).isEqualTo("DECIMAL");
    assertThat(ds.field("area_label").orElseThrow().uses()).containsExactly("r");
    assertThat(ds.field("pay_amount").orElseThrow().calculated()).isFalse();
    assertThat(ds.field("broken")).isEmpty();
    assertThatThrownBy(() -> CalcExpression.parse(" ")).isInstanceOf(CalcError.class);
  }
}
