package io.staffos.modeling;

import io.staffos.common.Hashing;
import io.staffos.datasource.DataSourceRecord;
import io.staffos.datasource.TableMeta;
import io.staffos.modeling.DatasetSpec.AggSpec;
import io.staffos.modeling.DatasetSpec.FieldSpec;
import io.staffos.modeling.DatasetSpec.MetricSpec;
import io.staffos.semantic.model.CountUnit;
import io.staffos.semantic.model.Enums.Additivity;
import io.staffos.semantic.model.Enums.AggFunction;
import io.staffos.semantic.model.Enums.Polarity;
import io.staffos.semantic.model.Enums.SemanticType;
import io.staffos.semantic.model.SemanticModel;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/** 根据列注释、单位和表的粒度建议指标。只有含义明确可加的度量才建议求和，明细表才建议记录数和逐条平均， 单价、比率、余额等不可加的度量留给管理员定义。 */
final class MetricIdeas {
    private static final Pattern STOCK =
            Pattern.compile("stock_qty|inventory_qty|库存件数|库存数量|库存量|在库数量|结存数量");

    /** 相加没有意义，或需要先确认口径的度量。 */
    private static final Pattern UNCLEAR =
            Pattern.compile(
                    "均价|平均|比例|比率|占比|单价|人数|用户|访客|去重|余额|百分|折扣|价格|售价|报价|容量|含量|质量|浓度|纯度"
                            + "|额定|标准|上限|下限|阈值|限额|额度|累计|库存|结存|期初|期末|系数|指数|温度|湿度|压力|速度|排名|序号|版本"
                            + "|每|均摊|人均|户均|日均|月均|年均|单位成本|单位费用|单位金额|存量|结余|本金|.*率$");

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
            Pattern.compile(".*(?:时长|工时|耗时|用时|小时数?|分钟数?|毫?秒数?|天数|停机时间|等待时间|处理时间)$");

    private static final Pattern SCORE = Pattern.compile(".*(?:评分|得分|分数|满意度|星级)$");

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
        AGE,
        OBSERVATION,
        SCORE
    }

    private final DatasetSpec draft;
    private final TableMeta base;
    private final List<String> primary;
    private final SemanticModel model;
    private final String kind;
    private final @Nullable DataSourceRecord file;
    private final Set<String> compoundKeys;

    MetricIdeas(
            DatasetSpec draft,
            TableMeta base,
            List<String> primary,
            SemanticModel model,
            String kind,
            @Nullable DataSourceRecord file,
            Set<String> compoundKeys) {
        this.draft = draft;
        this.base = base;
        this.primary = primary;
        this.model = model;
        this.kind = kind;
        this.file = file;
        this.compoundKeys = Set.copyOf(compoundKeys);
    }

    /** 一行是一次业务发生：有单列主键，且不是汇总、快照或基础资料。 */
    private boolean detail() {
        return primary.size() == 1
                && ("明细事实表".equals(kind) || "待确认".equals(kind))
                && !FieldNames.summary(base.remarks())
                && !FieldNames.master(base.remarks());
    }

    List<MetricSpec> of(AutoModeler.BusinessField concept, List<String> warnings) {
        try {
            return propose(concept, warnings);
        } catch (IllegalArgumentException conflict) {
            warnings.add("已阻止：「" + concept.name() + "」" + conflict.getMessage());
            return List.of();
        }
    }

    private List<MetricSpec> propose(AutoModeler.BusinessField concept, List<String> warnings) {
        FieldSpec f = draft.field(concept.key()).orElseThrow();
        if (!f.dataType().equalsIgnoreCase(concept.dataType())
                || concept.protectedField()
                || List.of("历史版本表", "桥表", "维表").contains(kind)) {
            return List.of();
        }
        if (file != null
                && primary.size() == 1
                && primary.getFirst().equalsIgnoreCase(f.column())) {
            var result = records(f);
            if (!result.isEmpty() && "条".equals(result.getFirst().unit())) {
                warnings.add("待核实：「" + f.name() + "」按非空编号计数，暂用“条”。请确认记录对象及业务量词。");
            }
            return result;
        }
        if (file != null
                && SourceDictionary.present(f)
                && (f.role() != SemanticType.MEASURE || f.hidden())) {
            warnings.add("待核实：「" + concept.name() + "」未核实为唯一的行标识，不能按记录对象计数。");
            return List.of();
        }
        if (f.role() == SemanticType.IDENTIFIER) {
            if (compoundKeys.contains(f.column().toLowerCase(Locale.ROOT))) {
                warnings.add("待核实：「" + concept.name() + "」属于复合关联键，不能只取一列作为独立对象数。");
                return List.of();
            }
            if (file != null) {
                return distinctValues(f);
            }
            return primary.size() == 1 && primary.getFirst().equalsIgnoreCase(f.column())
                    ? records(f)
                    : people(f, concept);
        }
        if (f.hidden() || f.role() != SemanticType.MEASURE) {
            return List.of();
        }
        return measure(f, concept.name(), warnings);
    }

    private List<MetricSpec> measure(FieldSpec f, String name, List<String> warnings) {
        if (!FieldInference.numeric(f.dataType().toUpperCase(Locale.ROOT))) {
            warnings.add("已阻止：「" + name + "」不是数值列，不能作为数量或金额。");
            return List.of();
        }
        String header = UnitClaims.header(base, f);
        var dictionary =
                file != null && SourceDictionary.present(f) ? SourceDictionary.read(file, f) : null;
        var pricing = PriceBasis.read(f, name, header, dictionary);
        if (pricing != null) {
            if (dictionary != null) {
                dictionary.resolve(f, header);
            }
            return price(f, pricing, warnings);
        }
        FileMeasure label;
        if (dictionary != null) {
            label = dictionary.resolve(f, header);
        } else {
            label = FileMeasure.read(name, header, f.description());
        }
        if (label == null || !UnitClaims.agree(label.unit(), header, f.column(), f.name(), name)) {
            warnings.add("已阻止：请核对「" + name + "」的表头、列注释和字段说明中的单位、币种及倍率。");
            return List.of();
        }
        return suggest(f, name, label, warnings);
    }

    private List<MetricSpec> price(FieldSpec field, PriceBasis price, List<String> warnings) {
        if (used(field.key())) {
            return List.of();
        }
        if (!detail() || !PriceBasis.available(draft, field)) {
            warnings.add("待核实：「" + price.name() + "」需要明细粒度、明确主时间和可核实的原始字段。");
            return List.of();
        }
        List<MetricSpec> output = new ArrayList<>();
        add(
                output,
                "price",
                price.name(),
                List.of(),
                "单价按" + price.basis() + "计价。作为独立指标仅算非空行的算术均值，不能直接相加。逐行计价须另核对数量及单位。",
                AggFunction.AVG,
                field,
                Additivity.NON_ADDITIVE,
                price.unit());
        return output;
    }

    private List<MetricSpec> suggest(
            FieldSpec f, String name, FileMeasure label, List<String> warnings) {
        String title = label.name();
        if (title.isBlank()
                || FileGrain.identifier(title)
                || title.matches(".*(?:编码|代码|序号|标志|状态|编号|证号|账号)$")) {
            return List.of();
        }
        if (PerUnitMeasure.limited(f, UnitClaims.header(base, f), title, label.unit())) {
            warnings.add("待核实：「" + title + "」可能是每单位用量、用时或已计算的均值。请明确对应的数量、有效行及汇总方式。");
            return List.of();
        }
        Kind type = classify(f, title, label.unit());
        if (type == null && title.endsWith("人数")) {
            warnings.add("待核实：「" + name + "」需区分人次合计和独立人数。请核对计数对象与去重范围。");
        } else if (file != null && type == null && title.matches("[A-Za-z][A-Za-z_0-9]*")) {
            warnings.add("待核实：「" + name + "」仅有数值类型，请先据来源字典核对名称、单位和汇总方式。");
        }
        if (type == null && SourceDictionary.present(f)) {
            warnings.add("待核实：「" + name + "」已有字段说明，尚无可靠的聚合依据。");
        }
        if (type == null || !usable(type) || used(f.key())) {
            return List.of();
        }
        return checkedMetric(f, label, type, warnings);
    }

    private List<MetricSpec> checkedMetric(
            FieldSpec f, FileMeasure label, Kind type, List<String> warnings) {
        String title = label.name();
        if (type != Kind.STOCK
                && type != Kind.AGE
                && type != Kind.SCORE
                && blocksSum(UnitClaims.header(base, f))) {
            warnings.add("已阻止：「" + f.name() + "」原始列不支持按新名称直接求和。");
            return List.of();
        }
        String selectedUnit = label.unit();
        String unit = !selectedUnit.isEmpty() ? selectedUnit : unit(f, type, title);
        if (unit == null
                || !unit.isEmpty() && !compatible(type, title, unit)
                || !UnitClaims.agree(unit, UnitClaims.header(base, f), f.name(), f.column())) {
            warnings.add("已阻止：请核对「" + f.name() + "」的单位和字段含义。");
            return List.of();
        }
        if (file != null && !supportedFile(type, unit)) {
            return List.of();
        }
        if (file != null && unit.isBlank()) {
            warnings.add("待核实：「" + title + "」未声明单位，采用前请核对量纲和倍率。");
        }
        return aggregate(f, title, type, unit);
    }

    /** 原列名中的口径限制优先于草稿重命名。改名不能把比率、价格或存量变成可加指标。 */
    static boolean blocksSum(String header) {
        var label = FileMeasure.split(header).name();
        return UNCLEAR.matcher(label).find()
                || SCORE.matcher(label).matches()
                || label.endsWith("年龄")
                || label.toLowerCase(Locale.ROOT)
                        .matches(
                                ".*(?:^|_)(?:avg|average|ratio|rate|price|balance|percentage|percent|pct|distinct|stock|inventory|score|age)(?:_|$).*");
    }

    /** 问数入口没有粒度证明，仅在明确的收支和发生量表头上给出可修改的求和建议。 */
    static boolean suggestFileSum(FieldSpec field, String header) {
        if (!field.name().equals(header)
                || blocksSum(header)
                || header.matches(
                        ".*(?:均|率|比重|价|余额|剩余|余量|结余|在库|存货|存量|快照|时点|累计|上期|目标|最大|最小|峰值|中位|等级|编码|代码|序号|编号|年龄|[%％‰/／]).*")) {
            return false;
        }
        var label = FileMeasure.read(header, header, "");
        if (label == null
                || FileGrain.identifier(label.name())
                || PerUnitMeasure.limited(field, header, label.name(), label.unit())) {
            return false;
        }
        String name = label.name();
        // 普通建模还有行粒度和来源字典可供核实。临时文件不能只凭结尾的“量”“数”或“额”判断。
        boolean money =
                MONEY.matcher(name).matches()
                                && name.matches(
                                        ".*(?:金额|销售额|交易额|成交额|营业额|运费|费用|收入|支出|成本|货款|退款|利润|毛利|税额|货值)")
                        || MONEY_WORD.matcher(name.toLowerCase(Locale.ROOT)).matches();
        boolean quantity =
                QUANTITY.matcher(name).matches()
                                && name.matches(
                                        ".*(?:数量|件数|箱数|台数|次数|份数|单数|笔数|订单数|销量|产量|流量|用量|能耗|浏览量|点击量|访问量)")
                        || QUANTITY_WORD.matcher(name.toLowerCase(Locale.ROOT)).matches();
        return (money || quantity)
                && (label.unit().isEmpty()
                        || compatible(money ? Kind.MONEY : Kind.QUANTITY, name, label.unit()));
    }

    private boolean supportedFile(Kind type, String unit) {
        if (type == Kind.STOCK
                || FieldNames.master(draft.name())
                || FieldNames.summary(draft.name())) {
            return false;
        }
        return detail()
                || !unit.isEmpty()
                        && base.columns().stream()
                                .noneMatch(c ->
                                        FileGrain.identifier(
                                                java.util.Objects.toString(c.remarks(), "")));
    }

    private List<MetricSpec> aggregate(FieldSpec f, String title, Kind type, String unit) {
        List<MetricSpec> out = new ArrayList<>();
        if (type == Kind.STOCK) {
            add(
                    out,
                    "",
                    "期末" + title,
                    List.of(),
                    "取周期末有数据当天的合计，不跨日累加",
                    AggFunction.SUM,
                    f,
                    Additivity.SEMI_ADDITIVE,
                    unit.isEmpty() ? "件" : unit);
            return out;
        }
        if (type != Kind.SCORE && type != Kind.AGE && type != Kind.OBSERVATION) {
            String note = type == Kind.MONEY && unit.isEmpty() ? "，请核对币种与单位" : "";
            add(
                    out,
                    "",
                    title,
                    sumWords(title),
                    "按主表原始记录求和，无额外过滤" + note,
                    AggFunction.SUM,
                    f,
                    Additivity.ADDITIVE,
                    unit);
        }
        if (detail()) {
            add(
                    out,
                    "avg",
                    "平均" + title,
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
        var measured = MEASURED.matcher(name);
        if (measured.matches()) {
            out.add(measured.group(1));
        }
        return out;
    }

    /** 「计费重量」也直接说「重量」。几个指标都有这种说法时由提问环节请用户选择。 */
    private static final Pattern MEASURED = Pattern.compile(".{2,}(重量|体积|面积|里程)");

    private String recordNoun(FieldSpec pk) {
        String noun = FieldNames.noun(base.remarks());
        if (file != null || noun.isEmpty() && pk.role() == SemanticType.IDENTIFIER) {
            String fieldNoun = FieldNames.entity(pk.name());
            if (fieldNoun.matches("[\\p{IsHan}]{2,20}")
                    && !fieldNoun.equals(pk.name())
                    && !PERSON.matcher(fieldNoun).matches()
                    && (file == null || FileGrain.recordIdentity(draft, pk.name()))) {
                noun = fieldNoun;
            } else if (file != null) {
                noun = "记录";
            }
        }
        return PERSON.matcher(noun).matches() ? "记录" : noun;
    }

    private List<MetricSpec> records(FieldSpec pk) {
        String noun = recordNoun(pk);
        String counter = countUnit(noun);
        if (file != null && SourceDictionary.present(pk)) {
            var dictionary = SourceDictionary.read(file, pk);
            if (PERSON.matcher(dictionary.object()).matches()
                    || !noun.equals("记录") && !noun.equals(dictionary.object())
                    || !counter.equals("条") && !counter.equals(dictionary.counter())) {
                throw new IllegalArgumentException("字典记录对象或计数单位与编号含义冲突。");
            }
            noun = dictionary.object();
            counter = dictionary.counter();
            var expected = countUnit(noun);
            if (!expected.equals("条") && !expected.equals(counter)) {
                throw new IllegalArgumentException("计数单位与声明的记录对象不一致。");
            }
        }
        return countRecords(pk, noun, counter);
    }

    private List<MetricSpec> countRecords(FieldSpec pk, String noun, String counter) {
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
        String countName = noun + "数";
        words = words.stream().distinct().filter(w -> !w.equals(countName)).toList();
        List<MetricSpec> out = new ArrayList<>();
        add(
                out,
                "count",
                noun + "数",
                words,
                file == null ? "按主表主键计数，包含全部状态，无额外过滤" : "按当前批次非空唯一的编号计数，包含全部状态。请确认一行对应一条业务记录及计数单位。",
                AggFunction.COUNT,
                pk,
                Additivity.ADDITIVE,
                FileMeasure.counter(pk, counter));
        return out;
    }

    private String countUnit(String noun) {
        if (noun.endsWith("单")) {
            return "单";
        }
        String unit = FileGrain.countUnit(noun);
        return unit.isEmpty() ? "条" : unit;
    }

    /** 人工声明的文件标识可以统计独立的非空编号。编号未必是全局业务对象，不推断跨范围身份。 */
    private List<MetricSpec> distinctValues(FieldSpec field) {
        if (field.hidden()
                || field.sensitivity() != 0
                || field.calculated()
                || used(field.key())
                || !FileGrain.identifier(field.name())
                || "快照表".equals(kind)
                || base.columns().stream()
                        .noneMatch(c ->
                                c.name().equalsIgnoreCase(field.column())
                                        && field.name().equals(c.remarks()))) {
            return List.of();
        }
        List<MetricSpec> out = new ArrayList<>();
        add(
                out,
                "distinct",
                "不同" + field.name() + "数",
                List.of(),
                "仅统计该标识的不同非空值。未核实跨组织身份时，不作为独立业务对象数。",
                AggFunction.COUNT_DISTINCT,
                field,
                Additivity.NON_ADDITIVE,
                "个");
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

    /** 仅有货币单位不能证明单价、余额或按期累计的数值可以相加。 */
    private boolean monetaryFlow(String unit, String name) {
        return detail()
                && name.matches(".+金")
                && unit.matches(".*元|港币")
                && !name.matches(".*(?:期初|期末|存量|结余|余额|本金|总计|合计|每|单位|月均|日均|人均).*");
    }

    private @Nullable Kind classify(FieldSpec f, String name, String declaredUnit) {
        String column = f.column().toLowerCase(Locale.ROOT);
        if (STOCK.matcher(column + " " + name).find()) {
            return Kind.STOCK;
        }
        if (name.endsWith("年龄")) {
            return Kind.AGE;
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
        if (MONEY.matcher(name).matches() || monetaryFlow(declaredUnit, name)) {
            return Kind.MONEY;
        }
        if (DURATION.matcher(name).matches()) {
            return Kind.DURATION;
        }
        if (QUANTITY.matcher(name).matches()) {
            return Kind.QUANTITY;
        }
        var inferred = physicalRole(name, declaredUnit);
        if (inferred != null) {
            return inferred;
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

    /** 只有逐条观测、明确的业务名称、可核实的粒度及单位同时成立时，才据物理量提出候选。 */
    private @Nullable Kind physicalRole(String label, String unit) {
        if (!detail()
                || !label.matches("[\\p{IsHan}]{2,24}")
                || unit.isBlank()
                || label.matches(
                        ".*(?:编号|汇总|合计|序列|水平|均值|配额|最大|最小|目标|单耗|定额|比重|比值|峰值|限值|密度|状态|标识|占用).*")) {
            return null;
        }
        var proof = UnitEvidence.of(unit);
        if (proof == null || !proof.dimension().matches("质量|长度|体积|时长")) {
            return null;
        }
        if (label.matches(".*(?:净重|毛重|总重)$") && proof.dimension().equals("质量")
                || label.matches(".*(?:距离|行程)$") && proof.dimension().equals("长度")) {
            return Kind.QUANTITY;
        }
        // 单位能证明观测值的量纲，不能证明跨行相加有意义。
        return Kind.OBSERVATION;
    }

    private @Nullable String unit(FieldSpec f, Kind type, String title) {
        String unit =
                base.columns().stream()
                        .filter(c -> c.name().equalsIgnoreCase(f.column()))
                        .map(c -> ColumnComment.measure(c.remarks()).unit())
                        .findFirst()
                        .orElse("");
        if (!unit.isEmpty()) {
            if (!compatible(type, title, unit)) {
                return null;
            }
            return unit;
        }
        if (type == Kind.DURATION) {
            for (String suffix : List.of("分钟", "小时", "毫秒", "秒", "天")) {
                if (title.endsWith(suffix + "数") || title.endsWith(suffix)) {
                    return suffix;
                }
            }
        }
        if (type != Kind.QUANTITY) {
            return "";
        }
        if (title.endsWith("人次") || title.endsWith("人次数")) {
            return "人次";
        }
        if (counterSuffix(title)) {
            return title.substring(title.length() - 2, title.length() - 1);
        }
        return switch (f.column().toLowerCase(Locale.ROOT)) {
            case "order_cnt" -> "单";
            case "page_view" -> "次";
            default ->
                    f.name().endsWith("件数")
                            ? "件"
                            : f.name().endsWith("次数") ? "次" : f.name().endsWith("单数") ? "单" : "";
        };
    }

    /** 同类计量词互相冲突也要停下，不能用外层括号覆盖原字段标注的单位。 */
    private static boolean compatible(Kind type, String title, String unit) {
        if (UnitEvidence.conflicts(title, unit)) {
            return false;
        }
        // 年龄和评分都是非可加度量，分别核对单位，不沿用时长的判定。
        if (type == Kind.AGE) {
            return unit.matches("年|岁|周岁|月|个月|天|日");
        }
        if (type == Kind.SCORE) {
            return unit.matches("分|[%％‰]");
        }
        if (unit.matches("岁|周岁")) {
            return false;
        }
        if (unit.matches("[%％‰]") || unit.matches(".*元|港币") != (type == Kind.MONEY)) {
            return false;
        }
        if (type == Kind.OBSERVATION) {
            return true;
        }
        if (unit.matches("(?i)小时|h|分钟|分|min|秒|s|毫秒|ms|天|日|个月|月|年") != (type == Kind.DURATION)) {
            return false;
        }
        if (type == Kind.QUANTITY && (title.endsWith("人次") || title.endsWith("人次数"))) {
            return unit.equals("人次");
        }
        if (type == Kind.QUANTITY && counterSuffix(title)) {
            return title.endsWith(unit + "数");
        }
        if (type == Kind.DURATION) {
            for (String suffix : List.of("毫秒", "分钟", "小时", "秒", "天")) {
                if (title.endsWith(suffix + "数") || title.endsWith(suffix)) {
                    return durationUnit(unit).equals(suffix);
                }
            }
        }
        return true;
    }

    private static boolean counterSuffix(String title) {
        return title.length() >= 2
                && title.endsWith("数")
                && CountUnit.recognized(title.substring(title.length() - 2, title.length() - 1));
    }

    private static String durationUnit(String unit) {
        return switch (unit.toLowerCase(Locale.ROOT)) {
            case "h" -> "小时";
            case "min", "分" -> "分钟";
            case "s" -> "秒";
            case "ms" -> "毫秒";
            case "日" -> "天";
            default -> unit;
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
                        Polarity.HIGHER_BETTER,
                        file == null ? null : FileGrain.evidence(file, f, function)));
    }
}
