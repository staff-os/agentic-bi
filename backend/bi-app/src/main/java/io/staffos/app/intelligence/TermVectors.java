package io.staffos.app.intelligence;

import io.staffos.common.Hashing;
import io.staffos.language.Vocabulary;
import java.text.Normalizer;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Stream;

/** 只用当前身份的目录学习词项权重。同义词证据只影响推荐，不能授权执行。 */
final class TermVectors {
    private static final Vocabulary TERMS = Vocabulary.of("concepts");
    private static final java.util.regex.Pattern ENDING =
            java.util.regex.Pattern.compile(TERMS.rx("label.ending") + "$");
    private static final java.util.regex.Pattern COUNT =
            java.util.regex.Pattern.compile(
                    Vocabulary.of("conditions").rx("ask.count") + "([\\p{L}]{1,8})$");
    private static final java.util.regex.Pattern COUNT_END =
            java.util.regex.Pattern.compile(TERMS.rx("label.count") + "$");
    private final Map<String, String> counters = new HashMap<>();
    private final Map<String, String> labels = new HashMap<>();
    private final Map<String, Double> idf = new HashMap<>();

    TermVectors(List<CatalogGraph.Document> docs) {
        for (var d : docs) {
            terms(d.text()).keySet().forEach(k -> idf.merge(k, 1.0, Double::sum));
            Stream.concat(Stream.of(d.name()), d.aliases().stream())
                    .map(TermVectors::clean)
                    .map(String::strip)
                    .distinct()
                    .forEach(t -> {
                        index(t, d.key());
                        var end = COUNT_END.matcher(t);
                        if (end.find() && end.start() > 0) {
                            counters.merge(
                                    t.substring(0, end.start()), d.key(), TermVectors::unique);
                        }
                        index(ENDING.matcher(t).replaceFirst(""), d.key());
                    });
        }
        idf.replaceAll((key, n) -> 1 + Math.log((1.0 + docs.size()) / (1 + n)));
    }

    private static String unique(String a, String b) {
        return a.equals(b) ? a : "";
    }

    private void index(String word, String key) {
        if (word.length() >= 2 && !word.isBlank()) {
            labels.merge(word, key, TermVectors::unique);
        }
    }

    static String clean(String s) {
        return Normalizer.normalize(s, Normalizer.Form.NFKC)
                .toLowerCase(Locale.ROOT)
                .replaceAll("[^\\p{L}\\p{N}]+", " ");
    }

    private static Map<String, Double> terms(String input) {
        String text = clean(input);
        Map<String, Double> out = new HashMap<>();
        for (String word : text.split(" ")) {
            for (int n = 1; n <= 3; n++) {
                for (int i = 0; i + n <= word.length(); i++) {
                    out.merge(word.substring(i, i + n), n == 1 ? 0.55 : 1.0, Double::sum);
                }
            }
        }
        return out;
    }

    double[] encode(String text) {
        var request = clean(text).strip();
        var period = ObjectGrammar.RELATIVE.matcher(request);
        if (!labels.containsKey(request) && period.lookingAt() && period.end() < request.length()) {
            request = request.substring(period.end()).strip();
        }
        var words = terms(request);
        var stem = ENDING.matcher(request).replaceFirst("");
        var key = labels.getOrDefault(request, labels.getOrDefault(stem, ""));
        var count = COUNT.matcher(request);
        if (key.isEmpty() && !labels.containsKey(request) && count.find()) {
            key = counters.getOrDefault(count.group(1), "");
        }
        if (!key.isEmpty()) {
            words.put("metric:" + key, 8.0);
        }
        return vector(words);
    }

    double[] document(CatalogGraph.Document doc) {
        var words = terms(doc.text());
        terms(doc.name()).forEach((term, count) -> words.merge(term, count, Double::sum));
        words.put("metric:" + doc.key(), 8.0);
        return vector(words);
    }

    private double[] vector(Map<String, Double> words) {
        double[] v = new double[512];
        words.forEach((k, count) -> {
            int hash = Hashing.sha256(k).substring(0, 8).hashCode();
            v[Math.floorMod(hash, v.length)] +=
                    (hash < 0 ? -1 : 1) * Math.sqrt(count) * idf.getOrDefault(k, 1.0);
        });
        return normalize(v);
    }

    static double[] normalize(double[] v) {
        double square = 0;
        for (double x : v) {
            square += x * x;
        }
        if (square > 0 && Double.isFinite(square)) {
            double scale = Math.sqrt(square);
            for (int i = 0; i < v.length; i++) {
                v[i] /= scale;
            }
        }
        return v;
    }

    static double score(double[] a, double[] b) {
        double dot = 0;
        for (int i = 0; i < a.length; i++) {
            dot += a[i] * b[i];
        }
        return dot;
    }
}
