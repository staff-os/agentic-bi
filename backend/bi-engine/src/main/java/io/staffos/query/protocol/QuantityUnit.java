package io.staffos.query.protocol;

import java.util.List;
import java.util.Locale;
import org.jspecify.annotations.Nullable;

/** 只支持固定倍率的同量纲换算，不猜箱规、币种或业务折算率。 */
public enum QuantityUnit {
    GRAM("质量", 1, "克", "g"),
    KILOGRAM("质量", 1000, "公斤", "千克", "kg"),
    TONNE("质量", 1000000, "吨", "t"),
    MILLILITRE("体积", 1, "毫升", "ml"),
    LITRE("体积", 1000, "升", "公升", "l"),
    METRE("距离", 1, "米", "m"),
    KILOMETRE("距离", 1000, "公里", "千米", "km"),
    SECOND("时间", 1, "秒", "秒钟", "s"),
    MINUTE("时间", 60, "分钟", "min"),
    HOUR("时间", 3600, "小时", "h");

    private final String kind;
    private final int factor;
    private final List<String> names;

    QuantityUnit(String kind, int factor, String... names) {
        this.kind = kind;
        this.factor = factor;
        this.names = List.of(names);
    }

    public String label() {
        return names.getFirst();
    }

    /** 只返回来自单位定义的整数倍率，供行级金额计算在汇总前统一单位。 */
    public int factorTo(QuantityUnit target) {
        if (!kind.equals(target.kind)) {
            return 0;
        }
        return factor;
    }

    /** 数量和单价分母之间的固定换算关系。计件只接受完全相同的量词。 */
    public record Scale(int numerator, int denominator) {}

    public static @Nullable Scale pricing(String amount, String basis) {
        if (io.staffos.semantic.model.CountUnit.recognized(basis)) {
            return basis.equals(amount) ? new Scale(1, 1) : null;
        }
        var from = parse(amount);
        var to = parse(basis);
        if (from == null || to == null || !from.kind.equals(to.kind)) {
            return null;
        }
        return new Scale(from.factor, to.factor);
    }

    public static @Nullable QuantityUnit parse(String unit) {
        for (var item : values()) {
            if (item.names.contains(unit.strip().toLowerCase(Locale.ROOT))) {
                return item;
            }
        }
        return null;
    }

    public SemanticQuery.@Nullable Derived from(String metric, String source) {
        var base = parse(source);
        if (base == null
                || !kind.equals(base.kind)
                || !metric.matches("[\\p{L}_][\\p{L}\\p{N}_]*")) {
            return null;
        }
        String key = "converted_" + name().toLowerCase(Locale.ROOT);
        return new SemanticQuery.Derived(
                key, metric + " * " + base.factor + ".0 / " + factor + ".0");
    }
}
