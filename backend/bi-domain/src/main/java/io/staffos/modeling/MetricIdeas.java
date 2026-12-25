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
import java.util.regex.Pattern;

/** 根据列注释、单位和表的粒度建议指标。只有含义明确可加的度量才建议求和，明细表才建议记录数和逐条平均， 单价、比率、余额等不可加的度量留给管理员定义。 */
final class MetricIdeas {
    private static final Pattern STOCK =
            Pattern.compile("stock_qty|inventory_qty|库存件数|库存数量|库存量|在库数量|结存数量");

    /** 相加没有意义，或需要先确认口径的度量。 */
    private static final Pattern UNCLEAR =
            Pattern.compile(
                    "均价|平均|比例|比率|占比|单价|人数|用户|访客|去重|余额|百分|折扣|价格|售价|报价|容量|含量|质量|浓度|纯度"
                            + "|额定|标准|上限|下限|阈值|限额|额度|累计|库存|结存|期初|期末|系数|指数|温度|湿度|压力|速度|排名|序号|版本"
                            + "|.*率$");

    private static final Pattern UNCLEAR_WORD =
            Pattern.compile(
                    "ratio|rate|price|avg|average|percent|pct|visitor|visitors|user|users|distinct|balance"
                        + "|limit|capacity|max|min|score|discount|temperature|version|sort|seq|rank");

    private static final Pattern MONEY =
            Pattern.compile(
                    ".*(?:金额|销售额|交易额|成交额|营业额|费|费用|收入|支出|成本|货款|尾款|款|利润|毛利|工资|奖金|税额|货值|损失|额)$");

    private static final Pattern QUANTITY =
            Pattern.compile(
                    ".*(?:数量|件数|箱数|台数|次数|份数|单数|笔数|行数|订单数|不良数|销量|产量|用量|电量|水量|气量|能耗|重量|体积|里程|面积|人次"
                            + "|浏览量|点击量|访问量|[\\p{IsHan}]量|[\\p{IsHan}]数)$");

    private static final Pattern DURATION =
            Pattern.compile(".*(?:时长|工时|耗时|用时|小时数|分钟数|天数|停机时间|等待时间|处理时间)$");

    private static final Pattern SCORE = Pattern.compile(".*(?:评分|得分|分数|满意度|星级|年龄)$");

    private static final Pattern MONEY_WORD =
            Pattern.compile("amount|amt|fee|fees|cost|revenue|income|expense|profit|gmv");
    private static final Pattern QUANTITY_WORD =
            Pattern.compile("quantity|qty|cnt|count|kwh|weight|volume|mileage|view|views");
    private static final Pattern DURATION_WORD =
            Pattern.compile("duration|hours|minutes|seconds|hrs|mins");

    private static final Pattern PERSON =
            Pattern.compile("用户|客户|患者|病人|会员|顾客|员工|学员|学生|司机|乘客|读者|居民|投保人|商户");

    private enum Kind {
        STOCK,
        MONEY,
        QUANTITY,
        DURATION,
        SCORE
    }

    private final DatasetSpec draft;
    private final TableMeta base;
    private final List<String> primary;
    private final SemanticModel model;
    private final String kind;

    MetricIdeas(
            DatasetSpec draft,
            TableMeta base,
            List<String> primary,
            SemanticModel model,
            String kind) {
        this.draft = draft;
        this.base = base;
        this.primary = primary;
        this.model = model;
        this.kind = kind;
    }

    /** 一行是一次业务发生：有单列主键，且不是汇总、快照或基础资料。 */
    private boolean detail() {
        return primary.size() == 1
                && ("明细事实表".equals(kind) || "待确认".equals(kind))
                && !FieldNames.summary(base.remarks())
                && !FieldNames.master(base.remarks());
    }

    List<MetricSpec> of(AutoModeler.BusinessField concept) {
        FieldSpec f = draft.field(concept.key()).orElseThrow();
        if (!f.dataType().equalsIgnoreCase(concept.dataType())
                || concept.protectedField()
                || List.of("历史版本表", "桥表", "维表").contains(kind)) {
            return List.of();
        }
        if (f.role() == SemanticType.IDENTIFIER) {
            return primary.size() == 1 && primary.getFirst().equalsIgnoreCase(f.column())
                    ? records(f)
                    : people(f, concept);
        }
        if (f.hidden() || f.role() != SemanticType.MEASURE) {
            return List.of();
        }
        Kind type = classify(f, concept.name());
        if (type == null || !usable(type) || used(f.key())) {
            return List.of();
        }
        String unit = unit(f, type);
        List<MetricSpec> out = new ArrayList<>();
        if (type == Kind.STOCK) {
            add(
                    out,
                    "",
                    "期末" + concept.name(),
                    List.of(),
                    "取周期末有数据当天的合计，不跨日累加",
                    AggFunction.SUM,
                    f,
                    Additivity.SEMI_ADDITIVE,
                    unit.isEmpty() ? "件" : unit);
            return out;
        }
        if (type != Kind.SCORE) {
            String note = type == Kind.MONEY && unit.isEmpty() ? "，请核对币种与单位" : "";
            add(
                    out,
                    "",
                    concept.name(),
                    sumWords(concept.name()),
                    "按主表原始记录求和，无额外过滤" + note,
                    AggFunction.SUM,
                    f,
                    Additivity.ADDITIVE,
                    unit);
        }
        if (detail() && !concept.name().matches(".*[A-Za-z].*")) {
            add(
                    out,
                    "avg",
                    "平均" + concept.name(),
                    List.of(),
                    "主表每条记录权重相同的算术平均，空值不参与",
                    AggFunction.AVG,
                    f,
                    Additivity.NON_ADDITIVE,
                    unit);
        }
        return out;
    }

    /** 存量需要时间才能取期末，快照表里只有存量可以汇总。 */
    private boolean usable(Kind type) {
        return type == Kind.STOCK ? draft.timeField() != null : !"快照表".equals(kind);
    }

    /** 「维修费用」也常说「维修费」。 */
    private static List<String> sumWords(String name) {
        List<String> out = new ArrayList<>();
        if (name.endsWith("费用") && name.length() > 3) {
            out.add(name.substring(0, name.length() - 1));
        } else if (name.endsWith("费") && name.length() >= 3) {
            out.add(name + "用");
        }
        if (!name.startsWith("总")
                && name.length() <= 8
                && name.matches(".*(?:额|费|费用|量|成本|收入|时长)$")) {
            out.add("总" + name);
        }
        var measured = MEASURED.matcher(name);
        if (measured.matches()) {
            out.add(measured.group(1));
        }
        return out;
    }

    /** 「计费重量」也直接说「重量」。几个指标都有这种说法时由提问环节请用户选择。 */
    private static final Pattern MEASURED = Pattern.compile(".{2,}(重量|体积|面积|里程)");

    private List<MetricSpec> records(FieldSpec pk) {
        String noun = FieldNames.noun(base.remarks());
        if (!detail() || noun.isEmpty() || used(pk.key())) {
            return List.of();
        }
        List<String> words = new ArrayList<>(List.of(noun + "量", noun + "数量"));
        String head = FieldNames.head(noun);
        if (head != null) {
            words.addAll(List.of(head + "数", head + "量", head + "数量"));
        }
        if (noun.length() >= 5 && noun.endsWith("单")) {
            // 「客房预订单」常说「预订单」。
            words.add(noun.substring(noun.length() - 3) + "数");
        }
        if (String.valueOf(base.remarks()).contains("记录")) {
            // 「门诊就诊记录」一行是一次就诊，也常说就诊记录数、就诊次数。
            String event = noun.length() >= 4 ? noun.substring(noun.length() - 2) : noun;
            words.addAll(List.of(noun + "记录数", event + "数", event + "记录数", event + "次数"));
        }
        words = words.stream().distinct().filter(w -> !w.equals(noun + "数")).toList();
        List<MetricSpec> out = new ArrayList<>();
        add(
                out,
                "count",
                noun + "数",
                words,
                "按主表主键计数，包含全部状态，无额外过滤",
                AggFunction.COUNT,
                pk,
                Additivity.ADDITIVE,
                noun.endsWith("单") ? "单" : noun.matches(".*(?:交易|付款|退款|支付|发票|合同)$") ? "笔" : "个");
        return out;
    }

    /** 同一个人可能出现多次，人数必须按标识去重。 */
    private List<MetricSpec> people(FieldSpec f, AutoModeler.BusinessField concept) {
        String entity = FieldNames.entity(concept.name());
        if (!detail() || !PERSON.matcher(entity).matches() || used(f.key())) {
            return List.of();
        }
        List<MetricSpec> out = new ArrayList<>();
        add(
                out,
                "distinct",
                entity + "数",
                List.of(entity + "数量", "去重" + entity + "数"),
                "按" + concept.name() + "去重计数，仅统计主表中出现过的" + entity,
                AggFunction.COUNT_DISTINCT,
                f,
                Additivity.NON_ADDITIVE,
                entity.equals("商户") ? "个" : "人");
        return out;
    }

    private boolean used(String field) {
        return draft.metrics().stream()
                .map(MetricSpec::aggregation)
                .anyMatch(a -> a != null && field.equals(a.field()));
    }

    private static @org.jspecify.annotations.Nullable Kind classify(FieldSpec f, String name) {
        String column = f.column().toLowerCase(Locale.ROOT);
        if (STOCK.matcher(column + " " + name).find()) {
            return Kind.STOCK;
        }
        if (SCORE.matcher(name).matches()) {
            return Kind.SCORE;
        }
        List<String> words = List.of(column.split("_"));
        // 「充电时长」的列名 duration_min 里的 min 是分钟，不是最小值。
        boolean minutes =
                words.size() > 1
                        && words.getLast().equals("min")
                        && DURATION.matcher(name).matches();
        if (UNCLEAR.matcher(name).find()
                || words.stream()
                        .limit(minutes ? words.size() - 1L : words.size())
                        .filter(w -> !w.equals("discount") || !MONEY.matcher(name).matches())
                        .anyMatch(w -> UNCLEAR_WORD.matcher(w).matches())) {
            return null;
        }
        if (MONEY.matcher(name).matches()) {
            return Kind.MONEY;
        }
        if (DURATION.matcher(name).matches()) {
            return Kind.DURATION;
        }
        if (QUANTITY.matcher(name).matches()) {
            return Kind.QUANTITY;
        }
        String last = words.getLast();
        boolean currency = words.stream().anyMatch(w -> MONEY_WORD.matcher(w).matches());
        if (currency) {
            return Kind.MONEY;
        }
        if (DURATION_WORD.matcher(last).matches()) {
            return Kind.DURATION;
        }
        return QUANTITY_WORD.matcher(last).matches() ? Kind.QUANTITY : null;
    }

    private String unit(FieldSpec f, Kind type) {
        String unit =
                base.columns().stream()
                        .filter(c -> c.name().equalsIgnoreCase(f.column()))
                        .map(c -> ColumnComment.of(c.remarks()).unit())
                        .findFirst()
                        .orElse("");
        if (!unit.isEmpty() || type != Kind.QUANTITY) {
            return unit;
        }
        return switch (f.column().toLowerCase(Locale.ROOT)) {
            case "order_cnt" -> "单";
            case "page_view" -> "次";
            default ->
                    f.name().endsWith("件数")
                            ? "件"
                            : f.name().matches(".*(?:次数|人次)$")
                                    ? "次"
                                    : f.name().endsWith("单数") ? "单" : "";
        };
    }

    private void add(
            List<MetricSpec> out,
            String suffix,
            String title,
            List<String> words,
            String definition,
            AggFunction function,
            FieldSpec f,
            Additivity additivity,
            String unit) {
        String key = draft.key() + "_" + f.key() + (suffix.isEmpty() ? "" : "_" + suffix);
        if (key.length() > 63) {
            key = key.substring(0, 45) + "_" + Hashing.shortSha256(key);
        }
        if (model.metric(key).isPresent() || draft.metric(key).isPresent()) {
            return;
        }
        boolean taken =
                draft.metrics().stream().anyMatch(m -> m.name().equals(title))
                        || model.metrics().stream().anyMatch(m -> m.name().equals(title));
        String name = taken ? draft.name() + "·" + title : title;
        if (name.length() > 64) {
            return;
        }
        // 重名时保留原说法作为同义词，提问时由系统列出两个指标请用户选择。
        List<String> synonyms = new ArrayList<>(words);
        if (taken) {
            synonyms.add(title);
        }
        out.add(
                new MetricSpec(
                        key,
                        name,
                        synonyms,
                        definition,
                        new AggSpec(function, f.key()),
                        null,
                        null,
                        List.of(),
                        additivity,
                        unit,
                        "number",
                        Polarity.HIGHER_BETTER));
    }
}
