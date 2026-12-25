package io.staffos.semantic.model;

import java.text.Normalizer;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import org.jspecify.annotations.Nullable;

/** 经配置审核的主题建议。仅能帮助用户选择指标，不能成为正式同义词。 */
public record Hint(
        String tenant,
        String domain,
        String metric,
        Measure measure,
        List<String> phrases,
        EvidenceRef evidence,
        @Nullable Topic topic) {
    /** 可选的业务动作。未声明时只按原有词表匹配。 */
    public enum Topic {
        REFUND,
        STOCK,
        TRADE,
        CONVERSION
    }

    public enum Measure {
        AMOUNT("CNY"),
        ITEMS("件"),
        ORDERS("单"),
        RATE("%");
        private final String unit;

        Measure(String unit) {
            this.unit = unit;
        }
    }

    /** 来源标识只供治理核查，解释文案由可信配置提供。 */
    public record EvidenceRef(String source, String caliber, String explanation) {
        public EvidenceRef {
            if (source.isBlank()
                    || caliber.isBlank()
                    || explanation.isBlank()
                    || explanation.length() > 80) {
                throw new IllegalArgumentException("业务词义必须注明来源、口径和简短说明");
            }
        }
    }

    public Hint {
        Objects.requireNonNull(measure);
        Objects.requireNonNull(evidence);
        if (tenant.isBlank()
                || domain.isBlank()
                || metric.isBlank()
                || phrases.isEmpty()
                || phrases.size() > 64) {
            throw new IllegalArgumentException("请限定租户、业务域、指标，每条建议最多 64 个词");
        }
        phrases = phrases.stream().map(Hint::normalize).distinct().toList();
        if (phrases.stream()
                .anyMatch(
                        p -> p.length() < 2 || p.length() > 40 || !p.matches("[\\p{L}\\p{N}]+"))) {
            throw new IllegalArgumentException("业务词只能包含 2 到 40 个文字或数字");
        }
    }

    public static String normalize(String word) {
        return Normalizer.normalize(word, Normalizer.Form.NFKC).strip().toLowerCase(Locale.ROOT);
    }

    public boolean matches(Metric target) {
        return metric.equals(target.key())
                && domain.equals(target.domain())
                && measure.unit.equals(target.unit())
                && evidence.caliber().equals(target.defaultCaliber());
    }
}
