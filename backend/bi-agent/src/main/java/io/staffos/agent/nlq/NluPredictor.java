package io.staffos.agent.nlq;

import io.staffos.agent.route.Intent;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Map;

/** 本地意图预测端口。仅接收本轮文本，不接收会话、目录或凭据。 */
@FunctionalInterface
public interface NluPredictor {
    Prediction predict(String text, Language language, long deadlineNanos);

    enum Language {
        ZH,
        EN,
        MIXED,
        UNKNOWN
    }

    /** 阈值与模型一同发布。未校准时将两项均置为一。 */
    record Prediction(String version, Map<Intent, Double> scores, double minimum, double margin) {
        public Prediction {
            scores = Map.copyOf(scores);
            if (version.isBlank()
                    || !valid(minimum)
                    || !valid(margin)
                    || scores.size() != Intent.values().length
                    || !scores.values().stream().allMatch(Prediction::valid)
                    || Math.abs(scores.values().stream().mapToDouble(Double::doubleValue).sum() - 1)
                            > 1e-6) {
                throw new IllegalArgumentException("意图分布或校准信息无效");
            }
        }

        private static boolean valid(double value) {
            return value >= 0 && value <= 1;
        }

        public Intent best() {
            return Arrays.stream(Intent.values())
                    .max(Comparator.comparingDouble(scores::get))
                    .orElseThrow();
        }

        public double gap() {
            var first = best();
            return scores.get(first)
                    - scores.entrySet().stream()
                            .filter(e -> e.getKey() != first)
                            .mapToDouble(Map.Entry::getValue)
                            .max()
                            .orElseThrow();
        }

        public boolean confident() {
            return scores.get(best()) > minimum && gap() > margin;
        }
    }
}
