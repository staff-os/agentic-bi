package io.staffos.app.intelligence;

import io.staffos.agent.nlq.HintResolver;
import io.staffos.app.config.VectorHintSettings;
import io.staffos.app.config.VectorHintSettings.Profile;
import io.staffos.semantic.model.Hint;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;

/** 小规模受审示例精确余弦检索。缓存只持有配置示例的向量，不留用户输入或密钥。 */
@Component
public final class SemanticHintIndex {
    private final EmbeddingSettings embeddings;
    private final VectorHintSettings config;
    private final Map<Key, List<double[]>> indexes = new ConcurrentHashMap<>();

    public SemanticHintIndex(EmbeddingSettings embeddings, VectorHintSettings config) {
        this.embeddings = embeddings;
        this.config = config;
    }

    private record Example(String metric, String text, boolean positive) {}

    private record Key(
            String tenant,
            String namespace,
            String url,
            String model,
            int dimensions,
            long revision,
            List<Example> examples) {}

    HintResolver.@Nullable Recall recall(String tenant, String namespace) {
        if (!config.enabled()
                || config.profiles().stream().noneMatch(p -> p.tenant().equals(tenant))) {
            return null;
        }
        var client = embeddings.current(tenant);
        if (client == null) {
            return null;
        }
        return (span, visible) -> {
            var examples = examples(tenant, visible);
            if (examples.isEmpty()) {
                return HintResolver.VectorMatch.unavailable();
            }

            var key =
                    new Key(
                            tenant,
                            namespace,
                            client.url(),
                            client.model(),
                            client.dimensions(),
                            client.revision(),
                            examples);
            if (indexes.size() >= 16 && !indexes.containsKey(key)) {
                indexes.clear();
            }
            var vectors =
                    indexes.computeIfAbsent(
                            key, k -> client.embed(examples.stream().map(Example::text).toList()));
            double[] input = client.embed(List.of(span)).getFirst();
            if (input.length != vectors.getFirst().length) {
                indexes.remove(key);
                throw new IllegalStateException("业务词向量维度已变化");
            }
            return nearest(input, examples, vectors);
        };
    }

    private List<Example> examples(String tenant, List<Hint> visible) {
        List<Example> out = new ArrayList<>();
        for (Profile p : config.profiles()) {
            if (!p.tenant().equals(tenant)
                    || visible.stream()
                            .noneMatch(h ->
                                    h.tenant().equals(tenant)
                                            && h.metric().equals(p.metric())
                                            && h.evidence().caliber().equals(p.caliber()))) {
                continue;
            }
            p.positive().forEach(s -> out.add(new Example(p.metric(), s, true)));
            p.negative().forEach(s -> out.add(new Example(p.metric(), s, false)));
            // 单次构建不超过嵌入服务的批量上限；超限时不能随意丢掉竞争指标。
            if (out.size() > 32) {
                throw new IllegalStateException("可见向量示例超过 32 条");
            }
        }
        return List.copyOf(out);
    }

    private HintResolver.VectorMatch nearest(
            double[] input, List<Example> examples, List<double[]> vectors) {
        Map<String, Double> positive = new HashMap<>();
        double negative = -1;
        for (int i = 0; i < examples.size(); i++) {
            var example = examples.get(i);
            double score = TermVectors.score(input, vectors.get(i));
            if (example.positive()) {
                positive.merge(example.metric(), score, Math::max);
            } else {
                negative = Math.max(negative, score);
            }
        }
        var ranked =
                positive.entrySet().stream()
                        .sorted(
                                Map.Entry.<String, Double>comparingByValue(
                                                Comparator.reverseOrder())
                                        .thenComparing(Map.Entry::getKey))
                        .toList();
        var best = ranked.getFirst();
        double runner = ranked.size() > 1 ? ranked.get(1).getValue() : -1;
        if (best.getValue() < config.minimum()
                || best.getValue() - Math.max(negative, runner) < config.margin()) {
            return HintResolver.VectorMatch.abstain();
        }
        return new HintResolver.VectorMatch(true, best.getKey());
    }
}
