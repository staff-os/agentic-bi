package io.staffos.agent.nlq;

import io.staffos.agent.nlq.ConditionalText.Part;
import io.staffos.agent.nlq.ConditionalText.Stage;
import io.staffos.language.Vocabulary;
import io.staffos.semantic.model.Dataset;
import io.staffos.semantic.model.Enums.Additivity;
import io.staffos.semantic.model.Enums.AggFunction;
import io.staffos.semantic.model.Enums.SemanticType;
import io.staffos.semantic.model.Metric;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/** 同一个数字只能属于一层：行条件下推到明确的原始度量列，汇总门槛留在所选指标的分组结果。 */
final class ConditionalLimits {
    private static final Vocabulary TERMS = Vocabulary.of("conditions");
    private static final Vocabulary QUERY = Vocabulary.of("query");
    private static final String OP = TERMS.rxGroup("compare");
    static final Pattern ORDERED =
            Pattern.compile("(?iu)(?:(?=\\p{Sm})|(?<![\\p{IsLatin}_]))" + OP + " *-?[0-9]");
    private static final Pattern LIMIT =
            Pattern.compile(
                    "(?iu)^(.{0,64}?) *(%s|%s) *(-?[0-9]{1,12}(?:\\.[0-9]{1,6})?) *([\\p{L}\\p{M}]{0,16})$"
                            .formatted(OP, TERMS.rx("equal")));
    private static final Pattern ONLY =
            Pattern.compile("(?iu)^" + TERMS.words("scope.keep") + " *");
    private static final Pattern BEFORE_ROW =
            Pattern.compile(
                    "(?iu)^%s(?=%s)"
                            .formatted(TERMS.words("scope.begin"), TERMS.words("scope.row")));
    private static final String LINK = TERMS.rx("link.of");
    private static final Pattern ROW =
            Pattern.compile(
                    "(?iu)^%s%s?%s? *"
                            .formatted(TERMS.words("scope.row"), TERMS.rx("scope.record"), LINK));
    // 先读表示已完成汇总的整词，再读可能是其前缀的计算方式。
    private static final Pattern TOTAL =
            Pattern.compile(
                    "(?iu)^(?:%s|%s)(?: *\\((.+)\\)| *(.+))?$|^(.+?)%s?(?:%s|%s)$"
                            .formatted(
                                    TERMS.words("scope.after"),
                                    QUERY.words("sum"),
                                    LINK,
                                    TERMS.rx("scope.total"),
                                    TERMS.rx("scope.after")));
    private static final Pattern ROW_SCOPE =
            Pattern.compile(
                    "(?iu)%s%s%s$"
                            .formatted(LINK, TERMS.rx("record.noun"), TERMS.rx("scope.within")));
    private static final Pattern GROUP_SCOPE =
            Pattern.compile(
                    "(?iu)%s((?:(?!%s)[^,]){0,24}?)%s?$"
                            .formatted(LINK, LINK, TERMS.rx("ask.which")));

    private final List<String> groups;
    private final LanguageCatalog catalog;
    private final Dataset dataset;
    private final Metric measure;
    private final List<Extra.RowLimit> rows = new ArrayList<>();
    private final List<Threshold> totals = new ArrayList<>();
    private final List<Quantity> quantities = new ArrayList<>();

    /** 仅对显式提供了单位并已成功换算的数值记录其归属层和标准值。 */
    record Quantity(boolean row, io.staffos.query.protocol.FilterNode bound) {}

    List<Quantity> quantities() {
        return List.copyOf(quantities);
    }

    ConditionalLimits(LanguageCatalog catalog, ConditionalText.Output output) {
        this.catalog = catalog;
        groups = output.request().groups();
        this.dataset = output.source();
        this.measure = catalog.model().metric(output.metric()).orElseThrow();
    }

    List<Extra.RowLimit> rows() {
        return List.copyOf(rows);
    }

    List<Threshold> totals() {
        return List.copyOf(totals);
    }

    static boolean numeric(String text) {
        return ORDERED.matcher(text).find()
                || ROW.matcher(text).find() && LIMIT.matcher(text).matches();
    }

    boolean add(Part part) {
        String original = ONLY.matcher(part.text()).replaceFirst("");
        var condition = withoutScope(original, part.stage());
        if (condition == null) {
            return false;
        }
        var match = LIMIT.matcher(condition);
        if (!match.matches()) {
            return false;
        }
        String name = match.group(1).strip();
        var row = ROW.matcher(name);
        boolean single = row.find();
        if (single) {
            name = row.replaceFirst("").strip();
        }
        var total = TOTAL.matcher(name);
        boolean aggregate = total.matches();
        if (single && (part.stage() == Stage.TOTAL || aggregate)
                || aggregate && part.stage() == Stage.ROW) {
            return false;
        }
        var op = NumericComparison.required(match.group(2));
        var amount = new BigDecimal(match.group(3));
        String unit = match.group(4);
        if (aggregate || part.stage() == Stage.TOTAL) {
            if (aggregate) {
                name =
                        Objects.toString(
                                        total.group(1),
                                        Objects.toString(
                                                total.group(2),
                                                Objects.toString(total.group(3), "")))
                                .strip();
            }
            return aggregate(name, op, amount, unit);
        }
        return (single || part.stage() == Stage.ROW) && row(name, op, amount, unit);
    }

    /** 记录中限定的是原始行；合计后的“有哪些”只能指向已声明的分组。其余后缀一律不删。 */
    private @Nullable String withoutScope(String input, Stage stage) {
        String text = BEFORE_ROW.matcher(input).replaceFirst("");
        var edge = ORDERED.matcher(text);
        if (!edge.find()) {
            return text;
        }
        var row = ROW_SCOPE.matcher(text);
        if (row.find(edge.end())) {
            return stage != Stage.TOTAL && ROW.matcher(text).find()
                    ? text.substring(0, row.start())
                    : null;
        }
        var suffix = GROUP_SCOPE.matcher(text);
        if (!suffix.find(edge.end())) {
            return text;
        }
        var head = text.substring(0, suffix.start());
        var check = LIMIT.matcher(head);
        if (groups.isEmpty()
                || stage == Stage.ROW
                || !check.matches()
                || stage != Stage.TOTAL && !TOTAL.matcher(check.group(1).strip()).matches()) {
            return null;
        }
        String asked = suffix.group(1).strip();
        if (asked.isEmpty()) {
            return head;
        }
        var names = catalog.groups(asked, catalog.dimensions(dataset));
        if (groups.size() != 1 || names.size() != 1) {
            return null;
        }
        var name = names.getFirst();
        return name.start() == 0
                        && name.end() == asked.length()
                        && name.key().equals(groups.getFirst())
                ? head
                : null;
    }

    private boolean aggregate(String name, String op, BigDecimal amount, String unit) {
        var model = catalog.model();
        var c = model.caliber(measure.defaultCaliber()).orElseThrow();
        var agg = c.aggregation();
        if (!name.isBlank() && !measure.equals(metric(name))
                || "eq".equals(op)
                || agg == null
                || c.additivity() != Additivity.ADDITIVE
                || agg.fn() != AggFunction.SUM && agg.fn() != AggFunction.COUNT) {
            return false;
        }
        var value = value(amount, unit, measure.unit());
        if (value == null
                || totals.stream().anyMatch(t -> !compatible(t.op(), t.value(), op, value))) {
            return false;
        }
        totals.add(new Threshold(measure.key(), op, value));
        if (!unit.isBlank()) {
            quantities.add(new Quantity(false, totals.getLast().node(null)));
        }
        return true;
    }

    private @Nullable Metric metric(String name) {
        var hits = catalog.measures(name);
        if (hits.size() != 1
                || hits.getFirst().start() != 0
                || hits.getFirst().end() != name.length()) {
            return null;
        }
        return catalog.model().metric(hits.getFirst().key()).orElse(null);
    }

    private record Field(Dataset.DatasetField field, String unit) {}

    private @Nullable Field field(String name) {
        if (name.isBlank() || dataset.customSql() || dataset.family() != null) {
            return null;
        }
        var model = catalog.model();
        var raw =
                SpokenField.resolve(
                        name, "", dataset, model, catalog.scope(), List.copyOf(model.metrics()));
        var metric = metric(name);
        if (metric == null) {
            return raw == null || !catalog.measures(name).isEmpty()
                    ? null
                    : new Field(raw.field(), raw.unit());
        }
        var c = model.caliber(metric.defaultCaliber()).orElseThrow();
        var agg = c.aggregation();
        if (!dataset.key().equals(c.dataset())
                || agg == null
                || agg.fn() != AggFunction.SUM
                || !c.filters().isEmpty()
                || c.additivity() != Additivity.ADDITIVE
                || !Objects.equals(c.timeField(), dataset.timeField())
                || raw != null && !raw.field().key().equals(agg.field())) {
            return null;
        }
        var f = dataset.field(agg.field()).orElse(null);
        return f == null ? null : new Field(f, Objects.toString(metric.unit(), ""));
    }

    private boolean row(String name, String op, BigDecimal amount, String unit) {
        var selected = field(name);
        if (selected == null) {
            return false;
        }
        var f = selected.field();
        if (f.calculated()
                || !f.inputs().isEmpty()
                || !f.alias().equals(dataset.baseAlias())
                || f.semanticType() != SemanticType.MEASURE
                || f.sensitivity() >= 2
                || f.sensitivity() > catalog.scope().clearance()
                || f.dimension() != null) {
            return false;
        }
        var value = value(amount, unit, selected.unit());
        if (value == null
                || rows.stream()
                        .anyMatch(r ->
                                r.field().equals(f.key())
                                        && !compatible(r.op(), r.value(), op, value))) {
            return false;
        }
        rows.add(new Extra.RowLimit(f.key(), name, "记录", op, value, selected.unit()));
        if (!unit.isBlank()) {
            quantities.add(new Quantity(true, rows.getLast().node()));
        }
        return true;
    }

    /** 仅接受一对互相兼容的上下界。相同方向、空区间及等值与区间混用需要重新表述。 */
    private static boolean compatible(String first, BigDecimal a, String second, BigDecimal b) {
        if (first.equals("eq") || second.equals("eq") || first.charAt(0) == second.charAt(0)) {
            return false;
        }
        int comparison = first.startsWith("g") ? a.compareTo(b) : b.compareTo(a);
        return comparison < 0 || comparison == 0 && first.endsWith("e") && second.endsWith("e");
    }

    private static @Nullable BigDecimal value(BigDecimal number, String unit, String defined) {
        if (unit.isEmpty()) {
            return number;
        }
        return MetricQuantity.convert(number, unit, defined);
    }
}
