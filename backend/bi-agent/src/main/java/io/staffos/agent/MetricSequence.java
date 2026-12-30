package io.staffos.agent;

import io.staffos.language.Vocabulary;
import io.staffos.query.protocol.SemanticQuery.MetricRef;
import io.staffos.semantic.model.SemanticModel;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;

/** 只调整平铺列的展示顺序。用已绑定口径的名称和正式别名定位；重名、重复点名或位置交叠时不重排。 */
final class MetricSequence {
    private MetricSequence() {}

    private record Span(int start, int end, MetricRef metric) {}

    static List<MetricRef> order(String message, List<MetricRef> current, SemanticModel model) {
        String text = Vocabulary.normalize(message);
        var spans = new ArrayList<Span>();
        for (var ref : current) {
            var metric = model.metric(ref.metric()).orElse(null);
            if (metric == null || ref.projection() != null) {
                return current;
            }
            var names =
                    Stream.concat(Stream.of(metric.name()), metric.synonyms().stream())
                            .map(Vocabulary::normalize)
                            .filter(t -> !t.isEmpty())
                            .distinct()
                            .toList();
            for (String label : names) {
                for (int i = text.indexOf(label); i >= 0; i = text.indexOf(label, i + 1)) {
                    int end = i + label.length();
                    if (!Vocabulary.inside(text, i) && !Vocabulary.inside(text, end)) {
                        spans.add(new Span(i, end, ref));
                    }
                }
            }
        }
        spans.sort(
                Comparator.comparingInt(Span::start)
                        .thenComparing(Comparator.comparingInt(Span::end).reversed()));
        var ordered = new ArrayList<MetricRef>();
        Span last = null;
        for (var span : spans) {
            if (last != null && span.start() < last.end()) {
                if (span.end() > last.end()
                        || span.start() == last.start()
                                && span.end() == last.end()
                                && !span.metric().equals(last.metric())) {
                    return current;
                }
                continue;
            }
            if (ordered.contains(span.metric())) {
                return current;
            }
            ordered.add(span.metric());
            last = span;
        }
        return ordered.size() == current.size() ? List.copyOf(ordered) : current;
    }
}
