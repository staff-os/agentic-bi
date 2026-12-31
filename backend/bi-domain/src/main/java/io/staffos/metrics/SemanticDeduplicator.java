package io.staffos.metrics;

import io.staffos.common.Scope;
import io.staffos.semantic.model.Aggregation;
import io.staffos.semantic.model.Dataset;
import io.staffos.semantic.model.FieldFilter;
import io.staffos.semantic.model.Metric;
import io.staffos.semantic.model.MetricCaliber;
import io.staffos.semantic.model.MetricExpression;
import io.staffos.semantic.model.SemanticModel;
import io.staffos.semantic.service.CaliberText;
import io.staffos.semantic.service.SemanticSearch;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;

/**
 * 创建指标前的防重检测：在当前用户可见且同租户的语义目录内，按「计算口径等价」「同字段相近口径」与「名称/同义词相似度」检测已有指标， 避免重复造轮子与同名异义。
 */
public final class SemanticDeduplicator {
    private static final double NAME_THRESHOLD = 0.60;
    private static final int MAX_MATCHES = 5;

    private SemanticDeduplicator() {}

    public enum MatchType {
        EXACT_CALIBER,
        SIMILAR_CALIBER,
        SIMILAR_NAME
    }

    public enum Suggestion {
        REUSE_EXISTING,
        NEW_CALIBER_VERSION,
        CONFIRM_DISTINCT
    }

    public record CheckRequest(
            @Nullable String excludeKey,
            @Nullable String name,
            @Nullable List<String> synonyms,
            @Nullable String dataset,
            @Nullable Aggregation aggregation,
            @Nullable Aggregation numerator,
            @Nullable Aggregation denominator,
            @Nullable List<FieldFilter> filters,
            @Nullable String timeField,
            @Nullable String expression) {
        public CheckRequest {
            synonyms = synonyms == null ? List.of() : List.copyOf(synonyms);
            filters = filters == null ? List.of() : List.copyOf(filters);
        }
    }

    public record DuplicateMatch(
            String metricKey,
            String metricName,
            String domain,
            MatchType matchType,
            double score,
            String reason,
            String caliberSummary,
            Suggestion suggestion) {}

    public static List<DuplicateMatch> check(SemanticModel model, Scope scope, CheckRequest req) {
        List<DuplicateMatch> hits = new ArrayList<>();
        String rawExclude = req.excludeKey();
        String exclude = rawExclude == null ? "" : rawExclude.strip();
        String reqName = req.name();
        List<String> reqSynonyms = req.synonyms();
        List<String> candidateNames =
                collectNames(
                        reqName == null ? "" : reqName,
                        reqSynonyms == null ? List.of() : reqSynonyms);
        String reqExpr = req.expression();
        String candidateExpr = normalizeExpr(reqExpr == null ? "" : reqExpr);
        Set<String> candidateDeps =
                candidateExpr.isEmpty()
                        ? Set.of()
                        : Set.copyOf(MetricExpression.metrics(candidateExpr));
        List<FieldFilter> reqFilters = req.filters();
        String candidateFilterSig = filterSignature(reqFilters == null ? List.of() : reqFilters);
        String reqDataset = req.dataset();
        String defaultTime =
                reqDataset == null || reqDataset.isBlank()
                        ? null
                        : model.dataset(reqDataset).map(Dataset::timeField).orElse(null);
        Candidate cand =
                new Candidate(req, candidateExpr, candidateDeps, candidateFilterSig, defaultTime);

        for (Metric m : model.metrics()) {
            if (!exclude.isEmpty() && m.key().equalsIgnoreCase(exclude)) {
                continue;
            }
            if (!SemanticSearch.queryable(model, m, scope)) {
                continue;
            }
            MetricCaliber c =
                    m.defaultCaliber() == null
                            ? null
                            : model.caliber(m.defaultCaliber()).orElse(null);
            String summary = c == null ? m.description() : CaliberText.describe(c, model);

            DuplicateMatch caliberHit = matchCaliber(m, c, summary, cand);
            if (caliberHit != null) {
                hits.add(caliberHit);
                continue;
            }
            double nameScore = bestNameSimilarity(candidateNames, m);
            if (nameScore >= NAME_THRESHOLD) {
                hits.add(
                        new DuplicateMatch(
                                m.key(),
                                m.name(),
                                m.domain(),
                                MatchType.SIMILAR_NAME,
                                round(nameScore),
                                "名称或同义词与已有指标高度相似，建议确认是否同一业务概念",
                                summary,
                                Suggestion.CONFIRM_DISTINCT));
            }
        }

        hits.sort(
                Comparator.comparingInt((DuplicateMatch d) -> d.matchType().ordinal())
                        .thenComparing(Comparator.comparingDouble(DuplicateMatch::score).reversed())
                        .thenComparing(DuplicateMatch::metricKey));
        return hits.size() > MAX_MATCHES
                ? List.copyOf(hits.subList(0, MAX_MATCHES))
                : List.copyOf(hits);
    }

    private record Candidate(
            CheckRequest req,
            String expr,
            Set<String> deps,
            String filterSig,
            @Nullable String defaultTime) {}

    private static @Nullable DuplicateMatch matchCaliber(
            Metric m, @Nullable MetricCaliber c, String summary, Candidate cand) {
        if (c == null) {
            return null;
        }
        CheckRequest req = cand.req();
        // Composite metric comparison
        if (!cand.expr().isEmpty() && c.isComposite()) {
            String existingExpr = normalizeExpr(c.expression());
            if (cand.expr().equals(existingExpr)) {
                return new DuplicateMatch(
                        m.key(),
                        m.name(),
                        m.domain(),
                        MatchType.EXACT_CALIBER,
                        1.0,
                        "复合表达式与已有指标完全一致，建议直接复用",
                        summary,
                        Suggestion.REUSE_EXISTING);
            }
            Set<String> existingDeps = Set.copyOf(MetricExpression.metrics(existingExpr));
            if (!cand.deps().isEmpty() && cand.deps().equals(existingDeps)) {
                return new DuplicateMatch(
                        m.key(),
                        m.name(),
                        m.domain(),
                        MatchType.SIMILAR_CALIBER,
                        0.85,
                        "引用了相同的原子指标依赖，建议核对是否重复定义",
                        summary,
                        Suggestion.NEW_CALIBER_VERSION);
            }
            return null;
        }
        // Atomic / ratio metric comparison
        String reqDataset = req.dataset();
        if (reqDataset == null || reqDataset.isBlank() || c.isComposite()) {
            return null;
        }
        if (!reqDataset.equals(c.dataset())) {
            return null;
        }
        boolean sameCore = sameCoreMeasure(req, c);
        if (!sameCore) {
            return null;
        }
        boolean sameFilters = cand.filterSig().equals(filterSignature(c.filters()));
        boolean sameTime = sameTimeField(req.timeField(), c.timeField(), cand.defaultTime());
        if (sameFilters && sameTime) {
            if (c.nonAdditive() != null
                    || c.isConversion()
                    || c.additivity() == io.staffos.semantic.model.Enums.Additivity.SEMI_ADDITIVE) {
                return new DuplicateMatch(
                        m.key(),
                        m.name(),
                        m.domain(),
                        MatchType.SIMILAR_CALIBER,
                        0.85,
                        "已有指标包含半累加快照或转化语义，建议核对计算逻辑是否一致",
                        summary,
                        Suggestion.NEW_CALIBER_VERSION);
            }
            return new DuplicateMatch(
                    m.key(),
                    m.name(),
                    m.domain(),
                    MatchType.EXACT_CALIBER,
                    1.0,
                    "与已有指标的数据集、聚合逻辑和过滤条件完全一致，建议直接复用",
                    summary,
                    Suggestion.REUSE_EXISTING);
        }
        return new DuplicateMatch(
                m.key(),
                m.name(),
                m.domain(),
                MatchType.SIMILAR_CALIBER,
                0.85,
                "与已有指标共用同一数据集与度量计算，仅过滤条件或时间字段不同，建议核对是否新增口径版本",
                summary,
                Suggestion.NEW_CALIBER_VERSION);
    }

    private static boolean sameTimeField(
            @Nullable String reqTimeField,
            @Nullable String caliberTimeField,
            @Nullable String defaultTime) {
        String candidateTime =
                reqTimeField != null && !reqTimeField.isBlank()
                        ? reqTimeField.strip()
                        : defaultTime;
        String existingTime =
                caliberTimeField != null && !caliberTimeField.isBlank()
                        ? caliberTimeField
                        : defaultTime;
        return candidateTime != null
                && !candidateTime.isBlank()
                && candidateTime.equals(existingTime);
    }

    private static boolean sameCoreMeasure(CheckRequest req, MetricCaliber c) {
        if (req.numerator() != null && req.denominator() != null && c.isRatio()) {
            return Objects.equals(req.numerator(), c.numerator())
                    && Objects.equals(req.denominator(), c.denominator());
        }
        if (req.aggregation() != null && !c.isRatio()) {
            return Objects.equals(req.aggregation(), c.aggregation());
        }
        return false;
    }

    private static String filterSignature(List<FieldFilter> filters) {
        if (filters == null || filters.isEmpty()) {
            return "";
        }
        return filters.stream()
                .map(f -> {
                    String op = f.op().toLowerCase(Locale.ROOT);
                    var stream =
                            f.values().stream()
                                    .map(v -> {
                                        String s = String.valueOf(v);
                                        return s.length() + ":" + s;
                                    });
                    if ("in".equals(op) || "not_in".equals(op)) {
                        stream = stream.sorted();
                    }
                    String field = f.field().toLowerCase(Locale.ROOT);
                    return field.length()
                            + ":"
                            + field
                            + "|"
                            + op.length()
                            + ":"
                            + op
                            + "|"
                            + stream.collect(Collectors.joining(","));
                })
                .sorted()
                .collect(Collectors.joining(";"));
    }

    private static String normalizeExpr(@Nullable String expr) {
        return expr == null ? "" : expr.replaceAll("\\s+", "").toLowerCase(Locale.ROOT);
    }

    private static List<String> collectNames(@Nullable String name, List<String> synonyms) {
        List<String> out = new ArrayList<>();
        if (name != null && !name.isBlank()) {
            out.add(norm(name));
        }
        for (String s : synonyms) {
            if (s != null && !s.isBlank()) {
                out.add(norm(s));
            }
        }
        return out;
    }

    private static double bestNameSimilarity(List<String> candidateNames, Metric m) {
        if (candidateNames.isEmpty()) {
            return 0.0;
        }
        List<String> existing = new ArrayList<>();
        existing.add(norm(m.key()));
        existing.add(norm(m.name()));
        for (String s : m.synonyms()) {
            if (s != null && !s.isBlank()) {
                existing.add(norm(s));
            }
        }
        double best = 0.0;
        for (String a : candidateNames) {
            for (String b : existing) {
                if (a.isEmpty() || b.isEmpty()) {
                    continue;
                }
                if (a.equals(b)) {
                    return 1.0;
                }
                double sim = dice(a, b);
                if (sim > best) {
                    best = sim;
                }
            }
        }
        return best;
    }

    private static String norm(String s) {
        return s.strip().toLowerCase(Locale.ROOT).replaceAll("[\\s_\\-]+", "");
    }

    private static double dice(String a, String b) {
        if (a.length() < 2 || b.length() < 2) {
            return a.contains(b) || b.contains(a) ? 0.7 : 0.0;
        }
        Set<String> sa = bigrams(a);
        Set<String> sb = bigrams(b);
        int common = 0;
        for (String g : sa) {
            if (sb.contains(g)) {
                common++;
            }
        }
        return (2.0 * common) / (sa.size() + sb.size());
    }

    private static Set<String> bigrams(String s) {
        Set<String> out = new HashSet<>();
        for (int i = 0; i < s.length() - 1; i++) {
            out.add(s.substring(i, i + 2));
        }
        return out;
    }

    private static double round(double v) {
        return Math.round(v * 100.0) / 100.0;
    }
}
