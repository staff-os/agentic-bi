package io.staffos.agent.nlq;

import io.staffos.agent.nlq.TableVocabulary.Column;
import io.staffos.language.Vocabulary;
import io.staffos.query.protocol.QuantityUnit;
import io.staffos.semantic.model.Enums.AggFunction;
import java.math.BigDecimal;
import java.util.Objects;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/** 显式数值先核对原口径的单位。倍率只能来自完整的单位声明，不能从业务列名中查找单个字。 */
record MetricQuantity(String basis, int power) {
    private static final Vocabulary WORDS = Vocabulary.of("comparison");
    private static final Vocabulary RATES = Vocabulary.of("rates");
    private static final Vocabulary UNITS = Vocabulary.of("units", "und");
    private static final String PHYSICAL = RATES.rxGroup("basis");
    private static final String MAGNITUDE = "(?!" + PHYSICAL + ")" + WORDS.rxGroup("magnitude");
    private static final String UNIT =
            "(?:%s|%s|%s|%s|%%)"
                    .formatted(
                            PHYSICAL,
                            RATES.rxGroup("money"),
                            WORDS.rx("extraUnits"),
                            UNITS.rx("quantity.countable"));
    private static final Pattern PARTS =
            Pattern.compile(
                    "(" + MAGNITUDE + ")?(" + UNIT + ")",
                    Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    private static final Pattern HEADER = Pattern.compile("\\(([^()]{1,24})\\)$");

    static String magnitude() {
        return MAGNITUDE;
    }

    static String unitPattern() {
        return UNIT;
    }

    static @Nullable MetricQuantity parse(String text) {
        var matcher = PARTS.matcher(Vocabulary.normalize(text));
        if (!matcher.matches()) {
            return null;
        }
        return of(matcher.group(1), matcher.group(2));
    }

    private static MetricQuantity of(@Nullable String magnitude, String unit) {
        String canonical = UnitRateRequirement.canonical(unit);
        if (WORDS.is("area", unit)) {
            canonical = "area";
        }
        if (WORDS.is("currency", unit)) {
            canonical = "cny";
        }
        int exponent = magnitude == null ? 0 : exponent(magnitude);
        if (canonical.equals("cny10k")) {
            canonical = "cny";
            exponent += 4;
        }
        return new MetricQuantity(canonical, exponent);
    }

    private static int exponent(String magnitude) {
        return switch (WORDS.meaning("magnitude", magnitude)) {
            case "hundred" -> 2;
            case "thousand" -> 3;
            case "tenThousand" -> 4;
            case "hundredThousand" -> 5;
            case "million" -> 6;
            case "tenMillion" -> 7;
            case "hundredMillion" -> 8;
            case "tenBillion" -> 10;
            case "hundredBillion" -> 11;
            case "trillion" -> 12;
            default -> throw new IllegalArgumentException("未声明的倍率");
        };
    }

    static BigDecimal scale(String declared) {
        var unit = parse(declared);
        return unit == null ? BigDecimal.ONE : BigDecimal.ONE.scaleByPowerOfTen(unit.power());
    }

    static @Nullable BigDecimal threshold(
            String raw, @Nullable String prefix, @Nullable String unit, Column field) {
        if (raw.length() > 24) {
            return null;
        }
        var value = new BigDecimal(raw);
        if (prefix == null && unit == null) {
            return value;
        }
        var declared = published(field);
        if (declared == null) {
            // 纯数量列允许不带倍率的通用计件说法。不能借此推导币种、箱规或换算倍率。
            var sum = field.metric(AggFunction.SUM);
            return prefix == null
                            && unit != null
                            && sum != null
                            && Objects.toString(sum.unit(), "").isBlank()
                            && WORDS.is("count.label", field.name())
                            && WORDS.is("count.item", unit)
                    ? value
                    : null;
        }
        if (unit == null) {
            return declared.basis().equals("%")
                    ? null
                    : value.scaleByPowerOfTen(
                            exponent(Objects.requireNonNull(prefix)) - declared.power());
        }
        var input = of(prefix, unit);
        return input.convert(value, declared);
    }

    static boolean money(MetricQuantity quantity) {
        return RATES.has("money." + quantity.basis());
    }

    static @Nullable MetricQuantity published(Column field) {
        var result = HEADER.matcher(TableVocabulary.normalize(field.name()));
        var annotated = result.find() ? parse(result.group(1)) : null;
        var metric = field.metric(AggFunction.SUM);
        if (metric == null || Objects.toString(metric.unit(), "").isBlank()) {
            return annotated;
        }
        var unit = parse(metric.unit());
        return unit != null && (annotated == null || unit.equals(annotated)) ? unit : null;
    }

    static @Nullable BigDecimal convert(BigDecimal value, String from, String to) {
        if (to == null || to.isBlank()) {
            return null;
        }
        var input = parse(from);
        var output = parse(to);
        if (input == null || output == null) {
            return Vocabulary.normalize(from).equals(Vocabulary.normalize(to)) ? value : null;
        }
        return input.convert(value, output);
    }

    private @Nullable BigDecimal convert(BigDecimal value, MetricQuantity to) {
        var scaled = value.scaleByPowerOfTen(power - to.power());
        if (basis.equals(to.basis())) {
            return scaled;
        }
        var source = physical(basis);
        var target = physical(to.basis());
        if (source == null || target == null || source.factorTo(target) == 0) {
            return null;
        }
        try {
            return scaled.multiply(BigDecimal.valueOf(source.factorTo(target)))
                    .divide(BigDecimal.valueOf(target.factorTo(source)));
        } catch (ArithmeticException inexact) {
            // 不舍入临界值，避免改变开闭区间的判定。
            return null;
        }
    }

    private static @Nullable QuantityUnit physical(String code) {
        for (var unit : QuantityUnit.values()) {
            if (unit.name().equalsIgnoreCase(code)) {
                return unit;
            }
        }
        return null;
    }
}
