package io.staffos.datasource.jdbc;

import io.staffos.common.IdentifierSensitivity;
import io.staffos.datasource.ValueCount;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Detects sentinel/fallback encodings (such as {@code -1}, {@code UNKNOWN}, {@code N/A}) in
 * non-sensitive low-cardinality columns and formats concise business notes.
 */
public final class FallbackValueDetector {

    private static final Set<String> SENTINELS =
            Set.of(
                    "",
                    "-1",
                    "-99",
                    "-999",
                    "9999",
                    "999999",
                    "UNKNOWN",
                    "N/A",
                    "NA",
                    "NONE",
                    "NULL",
                    "UNSPECIFIED",
                    "未知",
                    "暂无",
                    "无");

    private FallbackValueDetector() {}

    /** 只根据名称或说明增加保护，不覆盖调用方已确定的受限列。 */
    public static boolean isProtectedColumnName(String columnName) {
        return columnName == null
                || columnName.isBlank()
                || IdentifierSensitivity.level(columnName) >= 2;
    }

    /** Extracts sentinel/fallback entries from observed value counts. */
    public static List<ValueCount> detect(List<ValueCount> values) {
        List<ValueCount> out = new ArrayList<>();
        for (ValueCount vc : values) {
            String norm = vc.value() == null ? "" : vc.value().trim().toUpperCase(Locale.ROOT);
            if (SENTINELS.contains(norm)) {
                out.add(vc);
            }
        }
        return List.copyOf(out);
    }

    /**
     * Formats a concise note for prompts or modeling warnings; empty when no fallback codes exist.
     */
    public static String formatNote(List<ValueCount> fallbackCodes, long sampledRows) {
        if (fallbackCodes == null || fallbackCodes.isEmpty()) {
            return "";
        }
        String detail =
                fallbackCodes.stream()
                        .limit(3)
                        .map(vc -> {
                            String label = vc.value().isEmpty() ? "<空串>" : vc.value();
                            if (sampledRows > 0) {
                                double pct = 100.0 * vc.rows() / sampledRows;
                                return String.format(Locale.ROOT, "%s(%.1f%%)", label, pct);
                            }
                            return label;
                        })
                        .collect(Collectors.joining("、"));
        return "含兜底值：" + detail;
    }
}
