package io.staffos.modeling;

import io.staffos.language.Vocabulary;
import io.staffos.modeling.DatasetSpec.FieldSpec;
import io.staffos.modeling.DatasetSpec.MetricSpec;
import io.staffos.query.protocol.QuantityUnit;
import io.staffos.semantic.model.CountUnit;
import io.staffos.semantic.model.Enums.Additivity;
import io.staffos.semantic.model.Enums.AggFunction;
import io.staffos.semantic.model.Enums.SemanticType;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;

/** 单价必须同时有价格含义、币种和计价基准。不能把“金额”列加上分母就当成价格。 */
record PriceBasis(String name, String currency, String basis) {
    private static final Vocabulary TERMS = Vocabulary.of("measures");
    private static final String MONEY = TERMS.rx("unit.currency");
    private static final String DENOMINATOR = "[\\p{IsHan}a-zA-Z]{1,6}";
    private static final Pattern RATE =
            Pattern.compile("(?i)^(" + MONEY + ")\\s*[/／]\\s*(" + DENOMINATOR + ")$");
    private static final Pattern LABEL =
            Pattern.compile(
                    "(?i)^(.{1,32}?)\\s*[（(\\[【]\\s*("
                            + MONEY
                            + "\\s*[/／]\\s*"
                            + DENOMINATOR
                            + ")\\s*[)）\\]】]$");
    private static final Pattern NAMED =
            Pattern.compile(
                    "(?i)^(?:[\\p{IsHan}a-z0-9]{0,26}(?:单价|单位价格)|(?:[a-z0-9]+_)*unit_price)$");
    private static final Pattern UNSAFE = TERMS.pattern("currency.excluded");

    String unit() {
        return currency + "/" + basis;
    }

    /** 计价分母已独立比对，保留币种供来源字典核对原列名称。 */
    static String withoutBasis(String label) {
        var match = LABEL.matcher(label.strip());
        return match.matches()
                ? match.group(1) + "（" + parse("", match.group(2)).currency() + "）"
                : label;
    }

    static @Nullable PriceBasis read(
            FieldSpec f, String title, String header, @Nullable SourceDictionary dictionary) {
        String note = dictionary == null ? f.description().strip() : "";
        var declared = LABEL.matcher(title.strip());
        var raw = LABEL.matcher(header.strip());
        String name = FileMeasure.split(title).name();
        String rate = "";
        if (declared.matches()) {
            name = declared.group(1).strip();
            rate = declared.group(2);
        }
        if (raw.matches()) {
            rate = merge(rate, raw.group(2));
        }
        if (dictionary != null && !dictionary.basis().isEmpty()) {
            name = dictionary.name();
            rate = merge(rate, dictionary.unit() + "/" + dictionary.basis());
        }
        var supplemental = LABEL.matcher(note);
        if (supplemental.matches()) {
            rate = merge(rate, supplemental.group(2));
        } else if (RATE.matcher(note).matches()) {
            rate = merge(rate, note);
        }
        if (note.matches("^(?:计量)?单位\\s*[:：=].*[/／].*$")) {
            rate = merge(rate, note.replaceFirst("^(?:计量)?单位\\s*[:：=]\\s*", ""));
            note = "";
        }
        if (rate.isEmpty()) {
            if (unpriced(name, header, note)) {
                throw new IllegalArgumentException("需明确单价、币种和计价基准。");
            }
            return null;
        }
        // 普通说明和草稿显示名只能阻止有冲突的推断。它们不能单独作为计价分母的依据。
        if (!raw.matches() && !hasPublishedBasis(dictionary)) {
            throw new IllegalArgumentException("请由原表头、列注释或按来源版本核实的字典明确计价基准。");
        }
        var proof = parse(name, rate);
        if (!NAMED.matcher(name).matches() || UNSAFE.matcher(name).find()) {
            throw new IllegalArgumentException("按" + proof.unit() + "计价，须核对原始单价列，不可直接合计。");
        }
        String rawLabel = raw.matches() ? raw.group(1) : FileMeasure.split(header).name();
        if (!rawLabel.isEmpty()
                && !rawLabel.equals(name)
                && !rawLabel.matches("[a-zA-Z][a-zA-Z0-9_]{0,23}")) {
            throw new IllegalArgumentException("单价名称与来源列不一致。");
        }
        if (!UnitClaims.agree(proof.currency(), header, title, note, f.column())) {
            throw new IllegalArgumentException("单价币种或倍率有冲突。");
        }
        return proof;
    }

    private static boolean hasPublishedBasis(@Nullable SourceDictionary dictionary) {
        return dictionary != null && !dictionary.basis().isBlank();
    }

    private static boolean unpriced(String name, String header, String note) {
        return NAMED.matcher(name).matches()
                || NAMED.matcher(FileMeasure.split(header).name()).matches()
                || NAMED.matcher(FileMeasure.split(note).name()).matches()
                || header.matches(".*[（(].*[/／].*[)）]$");
    }

    private static String merge(String existing, String next) {
        if (!existing.isEmpty() && !parse("", existing).equals(parse("", next))) {
            throw new IllegalArgumentException("币种或计价基准不一致。");
        }
        return next;
    }

    static PriceBasis parse(String name, String rate) {
        var match = RATE.matcher(rate);
        if (!match.matches()) {
            throw new IllegalArgumentException("缺少可核实的单价单位。");
        }
        String basis = match.group(2);
        var quantity = QuantityUnit.parse(basis);
        if (quantity == null && !CountUnit.recognized(basis)) {
            throw new IllegalArgumentException("未确认计价基准，不能按件数或包装规格猜测。");
        }
        return new PriceBasis(
                name,
                UnitEvidence.canonicalCurrency(match.group(1)),
                quantity == null ? basis : quantity.label());
    }

    static boolean compatible(String from, String to) {
        if (CountUnit.recognized(to)) {
            return from.equals(to);
        }
        var quantity = QuantityUnit.parse(from);
        var price = QuantityUnit.parse(to);
        return quantity != null && price != null && quantity.factorTo(price) != 0;
    }

    static boolean available(DatasetSpec draft, FieldSpec field) {
        var time = draft.timeField();
        return field.sensitivity() == 0
                && !field.hidden()
                && !field.suspectedSensitive()
                && !field.calculated()
                && field.alias().equals(draft.base().alias())
                && field.role() == SemanticType.MEASURE
                && draft.segments().isEmpty()
                && !draft.base().customSql()
                && time != null
                && draft.field(time)
                        .filter(t ->
                                t.role() == SemanticType.TIME
                                        && !t.hidden()
                                        && t.sensitivity() == 0
                                        && !t.calculated()
                                        && t.alias().equals(draft.base().alias()))
                        .isPresent();
    }

    static boolean isRate(MetricSpec candidate) {
        return RATE.matcher(candidate.unit()).matches();
    }

    static boolean mentionsPrice(String text) {
        return LABEL.matcher(text.strip()).matches()
                || text.contains("计价基准")
                || text.matches("^(?:计量)?单位\\s*[:：=].*[/／].*$");
    }

    /** 审核后重核价格列和数量列，不允许修改分母、删掉配套列或将单价改成求和。 */
    static boolean current(
            QuantityProof proof,
            FieldSpec field,
            MetricSpec metric,
            String header,
            @Nullable SourceDictionary dictionary) {
        var draft = proof.draft();
        var agg = metric.aggregation();
        if (agg == null
                || agg.function() != AggFunction.AVG
                || metric.additivity() != Additivity.NON_ADDITIVE
                || !metric.filters().isEmpty()
                || !available(draft, field)
                || !isRate(metric)) {
            return false;
        }
        try {
            var actual = parse(metric.name(), metric.unit());
            if (metric.fileEvidence() != null
                    || dictionary != null
                    || mentionsPrice(header)
                    || mentionsPrice(field.name())
                    || mentionsPrice(field.description())) {
                var required = read(field, field.name(), header, dictionary);
                if (required == null || !actual.unit().equals(required.unit())) {
                    return false;
                }
            } else if (!UnitClaims.agree(
                    actual.currency(), header, field.name(), field.description())) {
                return false;
            }
            return draft.metrics().stream().anyMatch(amount -> proof.matches(metric, amount));
        } catch (IllegalArgumentException invalid) {
            return false;
        }
    }

    static List<MetricSpec> paired(
            List<MetricSpec> offered, QuantityProof proof, List<String> warnings) {
        return offered.stream()
                .filter(price -> {
                    if (!isRate(price)) {
                        return true;
                    }
                    if (Stream.concat(proof.draft().metrics().stream(), offered.stream())
                            .anyMatch(m -> proof.matches(price, m))) {
                        return true;
                    }
                    warnings.add("待核实：「" + price.name() + "」缺少同一明细和时间下的可用数量，不能跨计件单位换算。");
                    return false;
                })
                .toList();
    }
}
