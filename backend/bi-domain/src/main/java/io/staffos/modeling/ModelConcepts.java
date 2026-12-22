package io.staffos.modeling;

import io.staffos.common.Hashing;
import io.staffos.datasource.TableMeta;
import io.staffos.modeling.DatasetSpec.AggSpec;
import io.staffos.modeling.DatasetSpec.FieldSpec;
import io.staffos.modeling.DatasetSpec.MetricSpec;
import io.staffos.semantic.model.Enums.Additivity;
import io.staffos.semantic.model.Enums.AggFunction;
import io.staffos.semantic.model.Enums.Polarity;
import io.staffos.semantic.model.Enums.SemanticType;
import io.staffos.semantic.model.SemanticModel;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

/** 只解释列名、注释和既有绑定。指标定义是待确认建议，不推断货币币种、过滤条件或去重口径。 */
final class ModelConcepts {
  private static final Map<String, String> NAMES =
      Map.ofEntries(
          Map.entry("dt", "统计日期"),
          Map.entry("biz_date", "业务日期"),
          Map.entry("order_date", "订单日期"),
          Map.entry("order_id", "订单编号"),
          Map.entry("customer_id", "客户编号"),
          Map.entry("product_id", "商品编号"),
          Map.entry("region_code", "地区编码"),
          Map.entry("pay_amount", "支付金额"),
          Map.entry("order_amount", "订单金额"),
          Map.entry("sales_amount", "销售金额"),
          Map.entry("refund_amount", "退款金额"),
          Map.entry("stock_qty", "库存件数"),
          Map.entry("page_view", "浏览量"),
          Map.entry("visitor_cnt", "访客数"),
          Map.entry("quantity", "数量"),
          Map.entry("order_cnt", "订单数"),
          Map.entry("channel", "渠道"),
          Map.entry("amount", "金额"));

  private static final Map<String, String> PARTS =
      Map.ofEntries(
          Map.entry("online", "线上"),
          Map.entry("offline", "线下"),
          Map.entry("total", "总"),
          Map.entry("paid", "已支付"),
          Map.entry("pay", "支付"),
          Map.entry("payment", "付款"),
          Map.entry("refund", "退款"),
          Map.entry("gross", "毛"),
          Map.entry("net", "净"),
          Map.entry("sale", "销售"),
          Map.entry("sales", "销售"),
          Map.entry("store", "门店"),
          Map.entry("shop", "店铺"),
          Map.entry("order", "订单"),
          Map.entry("customer", "客户"),
          Map.entry("product", "商品"),
          Map.entry("region", "地区"),
          Map.entry("item", "商品"),
          Map.entry("buyer", "买家"),
          Map.entry("receiver", "收件人"),
          Map.entry("warehouse", "仓库"),
          Map.entry("supplier", "供应商"),
          Map.entry("click", "点击"),
          Map.entry("stock", "库存"),
          Map.entry("inventory", "库存"),
          Map.entry("price", "单价"),
          Map.entry("quantity", "数量"),
          Map.entry("qty", "数量"),
          Map.entry("cnt", "数"),
          Map.entry("count", "数"),
          Map.entry("amount", "金额"),
          Map.entry("date", "日期"),
          Map.entry("time", "时间"),
          Map.entry("name", "名称"),
          Map.entry("id", "编号"),
          Map.entry("code", "编码"),
          Map.entry("key", "键"));

  /** 只在所有词素都有明确业务含义时组合名称，未知缩写留给管理员。 */
  private static String businessName(FieldSpec field) {
    if (!field.name().equalsIgnoreCase(field.column())) {
      return field.name();
    }
    String key = lower(field.column());
    if (NAMES.containsKey(key)) {
      return NAMES.get(key);
    }
    var parts = key.split("_");
    if (parts.length < 2 || parts.length > 5) {
      return field.name();
    }
    var translated = new StringBuilder();
    for (String part : parts) {
      if (!PARTS.containsKey(part)) {
        return field.name();
      }
      translated.append(PARTS.get(part));
    }
    return translated.toString();
  }

  private ModelConcepts() {}

  static boolean sensitive(TableMeta.Column column) {
    return FieldInference.fileSensitivity(column.name().toLowerCase(Locale.ROOT)) >= 2
        || FieldInference.fileSensitivity(java.util.Objects.toString(column.remarks(), "")) >= 2;
  }

  /** 和现有草稿逐列比较。缺失与新增同时发生时只提示可能改名，不能擅自移植旧映射。 */
  static void drift(DatasetSpec spec, TableMeta table, List<String> messages) {
    var columns =
        table.columns().stream()
            .collect(Collectors.toMap(c -> lower(c.name()), c -> c, (x, y) -> x));
    int lost = 0;
    int changed = 0;
    for (var field : spec.fields()) {
      if (!field.alias().equals(spec.base().alias()) || field.calculated()) {
        continue;
      }
      var c = columns.remove(lower(field.column()));
      if (c == null) {
        lost++;
      } else if (!field.dataType().equalsIgnoreCase(c.dataType())) {
        changed++;
      }
    }
    if (!columns.isEmpty() || lost > 0 || changed > 0) {
      messages.add(
          "对照主表：未映射 "
              + columns.size()
              + " 列，缺失 "
              + lost
              + " 列，类型变化 "
              + changed
              + " 列。"
              + (lost > 0 && !columns.isEmpty() ? "可能有列改名，请核对原映射。" : "保留原有字段定义，请复核。"));
    }
  }

  static List<AutoModeler.BusinessField> describe(
      DatasetSpec spec, TableMeta base, SemanticModel model, List<String> pk) {
    List<AutoModeler.BusinessField> result = new ArrayList<>();
    var columns =
        base.columns().stream()
            .collect(Collectors.toMap(c -> lower(c.name()), c -> c, (a, b) -> a));
    for (FieldSpec f : spec.fields()) {
      if (!spec.base().alias().equals(f.alias()) || f.calculated()) {
        continue;
      }
      var c = columns.get(lower(f.column()));
      if (c == null) {
        continue;
      }
      boolean secret = protectedField(f, c);
      String name = secret ? "受保护字段" : businessName(f);
      boolean translate = !name.equals(f.name());
      String reason = c.remarks() != null ? "列注释" : translate ? "业务字段命名" : "字段与类型";
      if (f.dimension() != null && model.dimension(f.dimension()).isPresent()) {
        reason = "已绑定共享维度";
      }
      if (secret) {
        reason = "敏感字段不生成指标、不用于推断关联";
      }
      if (!secret && f.role() == SemanticType.MEASURE && ambiguous(f)) {
        reason = "非可加或去重口径待确认";
      }
      result.add(
          new AutoModeler.BusinessField(
              f.key(),
              name,
              f.role(),
              secret ? null : f.dimension(),
              reason,
              secret,
              translate && !secret,
              c.dataType(),
              c.nullable(),
              pk.indexOf(c.name()) + 1));
    }
    return List.copyOf(result);
  }

  private static boolean protectedField(FieldSpec f, TableMeta.Column c) {
    return f.suspectedSensitive()
        || f.sensitivity() >= 2
        || sensitive(c)
        || FieldInference.fileSensitivity(f.name()) >= 2;
  }

  private static String lower(String s) {
    return s.toLowerCase(Locale.ROOT);
  }

  static String kind(TableMeta table, List<AutoModeler.BusinessField> fields) {
    var name = lower(table.name());
    if (historical(name)) {
      return "历史版本表";
    }
    if (bridge(table)) {
      return "桥表";
    }
    if (name.contains("snapshot")
        || name.contains("inventory")
        || fields.stream().anyMatch(f -> f.name().contains("库存"))) {
      return "快照表";
    }
    if (name.startsWith("dim_") || name.startsWith("d_")) {
      return "维表";
    }
    if (fields.stream().anyMatch(f -> f.role() == SemanticType.MEASURE && !f.protectedField())) {
      return name.endsWith("_di") || name.contains("daily") ? "日汇总事实表" : "明细事实表";
    }
    return "待确认";
  }

  static boolean historical(String table) {
    return lower(table).matches(".*(_hist|_history|_scd[0-9]?|_archive)(_|$).*");
  }

  static boolean bridge(TableMeta t) {
    String name = lower(t.name());
    return name.matches(".*(^|_)(bridge|mapping|xref|link|map)(_|$).*")
        || t.columns().size() >= 2
            && t.columns().stream().allMatch(c -> lower(c.name()).matches(".+_(id|key|code)"));
  }

  static String grain(List<AutoModeler.BusinessField> fields, List<String> pk) {
    if (!pk.isEmpty()) {
      List<String> labels = new ArrayList<>();
      for (String key : pk) {
        var f =
            fields.stream()
                .filter(x -> x.key().equalsIgnoreCase(key) && !x.protectedField())
                .findFirst();
        if (f.isEmpty()) {
          return "";
        }
        labels.add(f.get().name());
      }
      return String.join(" × ", labels);
    }
    var labels =
        fields.stream()
            .filter(f -> !f.protectedField() && f.role() != SemanticType.MEASURE)
            .map(AutoModeler.BusinessField::name)
            .distinct()
            .toList();
    return labels.isEmpty() || labels.size() > 6 ? "" : String.join(" × ", labels);
  }

  private static boolean ambiguous(FieldSpec f) {
    return lower(f.column() + " " + f.name())
        .matches(
            ".*(ratio|rate|price|avg|percent|visitor|user|distinct|balance|unit_cost|均价|平均|比例|比率|单价|人数|用户|访客|去重|余额|百分|折扣).*");
  }

  static Optional<MetricSpec> metric(
      DatasetSpec d, AutoModeler.BusinessField concept, SemanticModel model, String kind) {
    var f = d.field(concept.key()).orElseThrow();
    if (!f.dataType().equalsIgnoreCase(concept.dataType())
        || concept.protectedField()
        || f.hidden()
        || f.role() != SemanticType.MEASURE
        || ambiguous(f)) {
      return Optional.empty();
    }
    String column = lower(f.column());
    String text = column + " " + concept.name();
    boolean stock = text.matches(".*(stock_qty|inventory_qty|库存件数|库存量).*");
    boolean amount = text.matches(".*(_amount|^amount |金额|销售额|交易额).*");
    boolean count = text.matches(".*(page_view|quantity|order_cnt|_qty|浏览量|数量|订单数|销量|点击量).*");
    if (!stock && !amount && !count
        || stock && d.timeField() == null
        || kind.equals("快照表") && !stock
        || Set.of("历史版本表", "桥表", "维表").contains(kind)) {
      return Optional.empty();
    }
    if (d.metrics().stream()
        .map(m -> m.aggregation())
        .anyMatch(m -> m != null && f.key().equals(m.field()))) {
      return Optional.empty();
    }
    return buildMetric(d, concept, model, stock, amount, f, column);
  }

  private static Optional<MetricSpec> buildMetric(
      DatasetSpec d,
      AutoModeler.BusinessField concept,
      SemanticModel model,
      boolean stock,
      boolean amount,
      FieldSpec f,
      String column) {
    String key = d.key() + "_" + f.key();
    if (key.length() > 63) {
      key = key.substring(0, 45) + "_" + Hashing.shortSha256(key);
    }
    if (model.metric(key).isPresent() || d.metric(key).isPresent()) {
      return Optional.empty();
    }
    String raw = stock ? "期末" + concept.name() : concept.name();
    String name = raw;
    if (d.metrics().stream().anyMatch(m -> m.name().equals(raw))
        || model.metrics().stream().anyMatch(m -> m.name().equals(raw))) {
      name = d.name() + "·" + name;
    }
    if (name.length() > 64) {
      return Optional.empty();
    }
    String unit =
        stock ? "件" : column.equals("order_cnt") ? "单" : column.equals("page_view") ? "次" : "";
    String definition =
        stock ? "取周期末有数据当天的合计，不跨日累加" : "按主表原始记录求和，无额外过滤" + (amount ? "，请核对币种与单位" : "");
    return Optional.of(
        new MetricSpec(
            key,
            name,
            List.of(),
            definition,
            new AggSpec(AggFunction.SUM, f.key()),
            null,
            null,
            List.of(),
            stock ? Additivity.SEMI_ADDITIVE : Additivity.ADDITIVE,
            unit,
            "number",
            Polarity.HIGHER_BETTER));
  }

  static FieldSpec rename(FieldSpec f, String name) {
    return new FieldSpec(
        f.key(),
        f.alias(),
        f.column(),
        f.dataType(),
        f.role(),
        name,
        f.description(),
        f.sensitivity(),
        f.hidden(),
        f.dimension(),
        f.suspectedSensitive(),
        f.calc());
  }
}
