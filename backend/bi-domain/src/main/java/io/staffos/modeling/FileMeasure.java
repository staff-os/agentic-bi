package io.staffos.modeling;

import io.staffos.modeling.DatasetSpec.FieldSpec;
import java.util.Locale;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/** 文件表头与草稿字段说明互相核对。只接受独立标注，不从示例数值或自然语言中猜测单位。 */
record FileMeasure(String name, String unit) {
    private static final Pattern SUFFIX =
            Pattern.compile("^(.{1,32}?)(?:_|\\s+)([\\p{IsHan}A-Za-z³㎡]{1,6})$");
    private static final Pattern NOTE = Pattern.compile("^(?:计量)?单位\\s*[:：]\\s*([^\\s]{1,8})$");
    private static final Pattern COUNTER = Pattern.compile("^计数单位\\s*[:：]\\s*([\\p{IsHan}]{1,2})$");

    static String counter(FieldSpec field, String original) {
        var match = COUNTER.matcher(field.description().strip());
        return original.equals("条") && match.matches() && !match.group(1).matches(".*[人户元克秒米升吨率].*")
                ? match.group(1)
                : original;
    }

    static @Nullable FileMeasure read(String title, String physical, String description) {
        var header = split(physical);
        var field = split(title);
        String unit = header.unit();
        if (!field.unit().isEmpty()) {
            if (!unit.isEmpty() && !unit.equals(field.unit())) {
                return null;
            }
            unit = field.unit();
        }
        String name = field.name();
        String note = description.strip();
        var declared = NOTE.matcher(note);
        if (!declared.matches() && note.matches("^(?:计量)?单位\\s*[:：].*")) {
            return null;
        }
        if (declared.matches()) {
            String supplied = split("度量（" + declared.group(1) + "）").unit();
            if (supplied.isEmpty() || !unit.isEmpty() && !unit.equals(supplied)) {
                return null;
            }
            unit = supplied;
        } else if (name.matches("[a-zA-Z]{1,3}[0-9]{0,4}")
                && !name.matches("(?i)id|key|pin|ssn|pwd|pii|avg|min|max|pct")
                && FieldInference.fileSensitivity(note) < 2
                && note.matches("[\\p{IsHan}]{2,24}[（(][\\p{IsHan}a-zA-Z]{1,6}[）)]")) {
            var dictionary = split(note);
            if (dictionary.unit().isEmpty() || !unit.isEmpty() && !unit.equals(dictionary.unit())) {
                return null;
            }
            name = dictionary.name();
            unit = dictionary.unit();
        }
        return new FileMeasure(name, unit);
    }

    private static FileMeasure split(String raw) {
        var label = ColumnComment.measure(raw);
        var separated = SUFFIX.matcher(raw.strip());
        if (label.unit().isEmpty() && separated.matches()) {
            label = ColumnComment.measure(separated.group(1) + "（" + separated.group(2) + "）");
        }
        if (label.unit().isEmpty()) {
            return new FileMeasure(raw, "");
        }
        String unit =
                switch (label.unit().toLowerCase(Locale.ROOT)) {
                    case "人民币元" -> "元";
                    case "kg" -> "千克";
                    case "g" -> "克";
                    case "km" -> "公里";
                    case "m" -> "米";
                    case "cm" -> "厘米";
                    case "ml" -> "毫升";
                    case "l" -> "升";
                    case "h" -> "小时";
                    case "min" -> "分钟";
                    case "s" -> "秒";
                    case "ms" -> "毫秒";
                    default -> label.unit();
                };
        return new FileMeasure(label.name(), unit);
    }
}
