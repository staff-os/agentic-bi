package io.staffos.modeling;

import io.staffos.datasource.TableMeta;
import io.staffos.language.Vocabulary;
import io.staffos.modeling.DatasetSpec.FieldSpec;

/** 用同步列的完整词素确认口径，避免只看金额或数量后缀时漏掉累计、单价和已计算结果。 */
final class ColumnEvidence {
    private static final Vocabulary TERMS = Vocabulary.of("measures");

    private static final Vocabulary MODEL = Vocabulary.of("modeling");

    private ColumnEvidence() {}

    /** 只有原生日期列、完整动作词、时间后缀和独立日期说明同时成立，才能区别联络动作和联络值。 */
    static int sensitivity(TableMeta.Column column) {
        int label = io.staffos.common.IdentifierSensitivity.level(column.remarks());
        int name = io.staffos.common.IdentifierSensitivity.level(column.name());
        if (label != 0
                || name < 2
                || column.primaryKey()
                || !column.dataType().equalsIgnoreCase("DATE")) {
            return Math.max(label, name);
        }
        var words = IdentifierWords.of(column.name());
        String note =
                java.util.Objects.toString(column.remarks(), "")
                        .strip()
                        .toLowerCase(java.util.Locale.ROOT);
        if (words.tokens().size() != 2
                || !MODEL.is("event.timeMarker", words.last())
                || note.length() < 2
                || note.length() > 32
                || MODEL.terms("event.dateSuffix").stream().noneMatch(note::endsWith)) {
            return name;
        }
        String action = words.tokens().getFirst();
        boolean activity =
                MODEL.terms("sensitive.contact").stream()
                        .anyMatch(stem -> matchesAction(action, stem));
        // 保留内部级别。已登记的更高密级仍由目录取最大值，预览遮罩仍独立生效。
        return activity ? 1 : name;
    }

    private static boolean matchesAction(String word, String stem) {
        for (var suffix : MODEL.terms("event.pastSuffix")) {
            String base = stem;
            for (var join : MODEL.terms("event.elision")) {
                if (stem.endsWith(join) && suffix.startsWith(join)) {
                    base = stem.substring(0, stem.length() - join.length());
                    break;
                }
            }
            if (word.equals(base + suffix)) {
                return true;
            }
        }
        return false;
    }

    static String key(TableMeta base, FieldSpec field) {
        return base.columns().stream()
                .filter(c -> c.name().equalsIgnoreCase(field.column()))
                .map(c -> IdentifierWords.of(c.name()).key())
                .findFirst()
                .orElseGet(() -> IdentifierWords.of(field.column()).key());
    }

    static boolean nonAdditive(String name) {
        var words = IdentifierWords.of(name);
        return words.any(TERMS, "nonadditive.word") || words.any(TERMS, "nonadditive.scope");
    }
}
