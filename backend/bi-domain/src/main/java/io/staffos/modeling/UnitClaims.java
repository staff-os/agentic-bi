package io.staffos.modeling;

import io.staffos.datasource.TableMeta;
import io.staffos.modeling.DatasetSpec.FieldSpec;
import java.util.LinkedHashSet;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

/** 合并独立声明。货币种类和数值倍率分别核对，不能将“币种为人民币”等同于“单位为元”。 */
final class UnitClaims {
    private static final Pattern BRACKETS =
            Pattern.compile(
                    "[（(\\[【]\\s*(?:(?:计量)?单位\\s*[:：=]?\\s*)?([^()（）\\[\\]【】]{1,20}?)\\s*[)）\\]】]");
    private static final Pattern MARKER =
            Pattern.compile(
                    "(?i)(计价基准|计量单位|金额单位|单位|币种|币别|货币|倍率|currency|unit|scale)\\s*[:：=]\\s*([^\\s,，;；。()（）\\[\\]【】]+)");
    private static final Pattern ISO =
            Pattern.compile("(?i)(?<![a-z])(?:CNY|RMB|USD|EUR|HKD)(?![a-z])");
    private static final Pattern MONETARY =
            Pattern.compile("(?:人民币元?|美元|美金|港元|港币|欧元|百万元|千万元|万元|千元|百元|亿元)");
    private final Set<String> units = new LinkedHashSet<>();
    private final Set<String> currencies = new LinkedHashSet<>();
    private final Set<String> factors = new LinkedHashSet<>();
    private boolean invalid;

    static String header(TableMeta table, FieldSpec field) {
        return table.columns().stream()
                .filter(c -> c.name().equalsIgnoreCase(field.column()))
                .map(c -> Objects.toString(c.remarks(), ""))
                .findFirst()
                .orElse("");
    }

    static boolean agree(String selected, String... descriptions) {
        var claims = new UnitClaims();
        claims.unit(selected);
        for (var text : descriptions) {
            claims.inspect(text.strip());
        }
        return claims.consistent();
    }

    private void inspect(String text) {
        if (text.isEmpty()) {
            return;
        }
        var named = MARKER.matcher(text);
        while (named.find()) {
            String key = named.group(1);
            String value = named.group(2);
            if (key.matches("(?i)币种|币别|货币|currency")) {
                currency(value);
            } else if (key.matches("(?i)倍率|scale")) {
                factors.add(value);
            } else if ("计价基准".equals(key)) {
                invalid = true;
            } else {
                required(value);
            }
        }
        // 独立币种标记不再参与倍率推断。
        String remaining = named.replaceAll(" ");
        var bracket = BRACKETS.matcher(remaining);
        while (bracket.find()) {
            unit(bracket.group(1).strip());
        }
        var iso = ISO.matcher(remaining);
        while (iso.find()) {
            unit(iso.group());
        }
        var money = MONETARY.matcher(remaining);
        while (money.find()) {
            unit(money.group());
        }
        unit(FileMeasure.split(remaining).unit());
        unit(remaining);
    }

    private void currency(String raw) {
        UnitEvidence value = UnitEvidence.of(raw);
        if (value == null || !value.dimension().equals("金额")) {
            invalid = true;
        } else {
            currencies.add(value.base());
        }
    }

    private void required(String raw) {
        if (UnitEvidence.of(raw) == null) {
            invalid = true;
        }
        unit(raw);
    }

    private void unit(String raw) {
        if (raw.length() > 12 || raw.isBlank()) {
            return;
        }
        var value = UnitEvidence.of(raw);
        if (value != null) {
            units.add(value.unit());
            if ("金额".equals(value.dimension())) {
                currencies.add(value.base());
            }
        }
    }

    private boolean consistent() {
        if (invalid || currencies.size() > 1 || units.size() > 1) {
            return false;
        }
        if (units.isEmpty()) {
            return factors.isEmpty();
        }
        var proof = UnitEvidence.of(units.iterator().next());
        return proof != null
                && (currencies.isEmpty() || proof.dimension().equals("金额"))
                && factors.stream().allMatch(proof::matches);
    }
}
