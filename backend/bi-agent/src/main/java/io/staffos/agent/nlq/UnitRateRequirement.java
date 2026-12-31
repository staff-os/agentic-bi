package io.staffos.agent.nlq;

import io.staffos.language.Vocabulary;
import io.staffos.query.protocol.QuantityUnit;
import io.staffos.query.protocol.SemanticQuery;
import io.staffos.semantic.model.Metric;
import io.staffos.semantic.model.SemanticModel;
import java.util.Locale;
import java.util.Objects;
import java.util.regex.Pattern;

/** 每单位的价格、成本和产出必须有可验证的分母。日期分组、每条记录和实体量词另行处理。 */
final class UnitRateRequirement {
    private static final Vocabulary RATES = Vocabulary.of("rates");
    private static final Pattern RATE =
            Pattern.compile(
                    "(?iu)%s\\s*(%s)(?![\\p{IsLatin}\\p{M}])"
                            .formatted(RATES.words("per"), RATES.rxGroup("basis")));
    private static final Pattern RATIO =
            Pattern.compile(
                    "ratio\\(\\s*([\\p{L}_][\\p{L}\\p{N}_]*)\\s*,\\s*([\\p{L}_][\\p{L}\\p{N}_]*)\\s*\\)");

    private UnitRateRequirement() {}

    static boolean missing(String message, SemanticQuery query, SemanticModel model) {
        var matcher = RATE.matcher(Vocabulary.normalize(message));
        if (!matcher.find()) {
            return false;
        }
        String expected = canonical(matcher.group(1));
        if (matcher.find() || query.metrics().isEmpty()) {
            return true;
        }
        if (query.derived().size() == 1 && query.metrics().size() == 2) {
            var ratio = RATIO.matcher(query.derived().getFirst().expr());
            if (!ratio.matches()
                    || ratio.group(1).equals(ratio.group(2))
                    || query.metrics().stream().anyMatch(r -> r.projection() != null)) {
                return true;
            }
            return query.metrics().stream().noneMatch(r -> r.metric().equals(ratio.group(2)))
                    || query.metrics().stream().noneMatch(r -> r.metric().equals(ratio.group(1)))
                    || !expected.equals(canonical(unit(model, ratio.group(2))));
        }
        if (!query.derived().isEmpty() || query.metrics().size() != 1) {
            return true;
        }
        var ref = query.metrics().getFirst();
        var projection = ref.projection();
        String key = ref.metric();
        if (projection != null) {
            if (!projection.pricing()) {
                return true;
            }
            key = Objects.toString(projection.value(), "");
        }
        String[] parts = unit(model, key).split("[/／]", -1);
        return parts.length != 2 || parts[0].isBlank() || !expected.equals(canonical(parts[1]));
    }

    private static String unit(SemanticModel model, String key) {
        return model.metric(key).map(Metric::unit).orElse("");
    }

    /** 单位词表只做别名归一，不能用同量纲的不同倍率代替原单位。 */
    static String canonical(String unit) {
        // 电量按「度」登记，单说「每度」可能是温度或角度，因此不放进单位词表。
        if (RATES.is("unit.electricity", unit)) {
            return "kwh";
        }
        String basis = RATES.meaning("basis", unit);
        if (!basis.isEmpty()) {
            return basis;
        }
        String money = RATES.meaning("money", unit);
        if (!money.isEmpty()) {
            return money;
        }
        var aligned = QuantityUnit.parse(unit);
        return aligned == null
                ? Vocabulary.normalize(unit)
                : aligned.name().toLowerCase(Locale.ROOT);
    }
}
