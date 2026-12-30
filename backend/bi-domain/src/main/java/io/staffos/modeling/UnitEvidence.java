package io.staffos.modeling;

import io.staffos.language.Vocabulary;
import io.staffos.semantic.model.CountUnit;
import java.math.BigDecimal;
import java.util.Locale;
import org.jspecify.annotations.Nullable;

/** 数值仍以来源单位存储和聚合。倍率只用于核实声明，不在建模阶段换算数据。 */
record UnitEvidence(String dimension, String unit, String base, String factor) {
    static @Nullable UnitEvidence of(String unit) {
        if (unit.isBlank()) {
            return null;
        }
        String normalized = canonicalCurrency(unit);
        if (CountUnit.recognized(normalized)) {
            return new UnitEvidence(
                    normalized.equals("人次") ? "发生次数" : "计数", normalized, normalized, "1");
        }
        String known = ColumnComment.measure("数值（" + normalized + "）").unit();
        if (known.isEmpty()) {
            return null;
        }
        return switch (known.toLowerCase(Locale.ROOT)) {
            case "克", "g" -> new UnitEvidence("质量", "克", "克", "1");
            case "kg", "千克", "公斤" -> new UnitEvidence("质量", "千克", "克", "1000");
            case "吨", "t" -> new UnitEvidence("质量", "吨", "克", "1000000");
            case "毫秒", "ms" -> new UnitEvidence("时长", "毫秒", "秒", "0.001");
            case "秒", "s" -> new UnitEvidence("时长", "秒", "秒", "1");
            case "分钟", "min" -> new UnitEvidence("时长", "分钟", "秒", "60");
            case "小时", "h" -> new UnitEvidence("时长", "小时", "秒", "3600");
            case "米", "m" -> new UnitEvidence("长度", "米", "米", "1");
            case "公里", "千米", "km" -> new UnitEvidence("长度", "公里", "米", "1000");
            case "厘米", "cm" -> new UnitEvidence("长度", "厘米", "米", "0.01");
            case "毫米", "mm" -> new UnitEvidence("长度", "毫米", "米", "0.001");
            case "毫升", "ml" -> new UnitEvidence("体积", "毫升", "升", "0.001");
            case "升", "l" -> new UnitEvidence("体积", "升", "升", "1");
            case "立方", "立方米", "m³" -> new UnitEvidence("体积", "立方米", "升", "1000");
            case "度", "千瓦时", "kwh" -> new UnitEvidence("电量", "千瓦时", "千瓦时", "1");
            case "兆瓦时", "mwh" -> new UnitEvidence("电量", "兆瓦时", "千瓦时", "1000");
            case "千瓦", "kw" -> new UnitEvidence("功率", "千瓦", "千瓦", "1");
            case "元", "人民币元" -> money("元", "1");
            case "百元" -> money(known, "100");
            case "千元" -> money(known, "1000");
            case "万元" -> money(known, "10000");
            case "百万元" -> money(known, "1000000");
            case "千万元" -> money(known, "10000000");
            case "亿元" -> money(known, "100000000");
            case "欧元", "美元", "港币" -> new UnitEvidence("金额", known, known, "1");
            case "%", "％" -> new UnitEvidence("比例", "%", "原值", "0.01");
            case "‰" -> new UnitEvidence("比例", known, "原值", "0.001");
            case "人" -> new UnitEvidence("人数", known, known, "1");
            default -> new UnitEvidence("原单位", known, known, "1");
        };
    }

    static String canonicalCurrency(String label) {
        return switch (label.strip().toUpperCase(Locale.ROOT)) {
            case "RMB", "CNY", "人民币", "人民币元" -> "元";
            case "USD", "美金" -> "美元";
            case "EUR" -> "欧元";
            case "HKD", "港元" -> "港币";
            default -> label.strip();
        };
    }

    private static UnitEvidence money(String unit, String factor) {
        return new UnitEvidence("金额", unit, "元", factor);
    }

    static boolean same(String a, String b) {
        if (a.equals(b)) {
            return true;
        }
        var value = of(a);
        return value != null && value.equals(of(b));
    }

    /** 仅对字段已明确声明的量纲消歧，不能凭克、元等推测它指向哪项业务。 */
    static boolean conflicts(String title, String unit) {
        var declared = of(unit);
        if (declared == null) {
            return false;
        }
        var terms = Vocabulary.of("measures");
        String expected = "";
        if (terms.is("dimension.mass", IdentifierWords.of(title).last())
                || terms.terms("dimension.mass").stream().anyMatch(title::endsWith)) {
            expected = "质量";
        } else if (terms.is("dimension.distance", IdentifierWords.of(title).last())
                || terms.terms("dimension.distance").stream().anyMatch(title::endsWith)) {
            expected = "长度";
        } else if (terms.is("dimension.volume", IdentifierWords.of(title).last())
                || terms.terms("dimension.volume").stream().anyMatch(title::endsWith)) {
            expected = "体积";
        }
        return !expected.isEmpty() && !expected.equals(declared.dimension());
    }

    boolean matches(String multiplier) {
        return multiplier.isEmpty()
                || multiplier.matches("[0-9]{1,12}(?:\\.[0-9]{1,8})?")
                        && new BigDecimal(multiplier).compareTo(new BigDecimal(factor)) == 0;
    }

    String explain() {
        if (dimension.equals("比例") || dimension.equals("原单位") || "1".equals(factor)) {
            return dimension + " · " + unit;
        }
        return dimension + " · " + unit + "（1 " + unit + " = " + factor + " " + base + "，保留原单位）";
    }
}
