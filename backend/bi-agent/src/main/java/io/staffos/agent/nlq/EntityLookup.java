package io.staffos.agent.nlq;

import io.staffos.common.OperationContext;
import io.staffos.common.Scope;
import io.staffos.query.QueryService;
import io.staffos.query.time.Today;
import io.staffos.semantic.model.Dataset;
import io.staffos.semantic.model.Dimension;
import io.staffos.semantic.model.Dimension.DimensionValue;
import io.staffos.semantic.model.SemanticModel;
import io.staffos.semantic.service.SemanticSearch;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/**
 * 在业务数据里查找问题提到的名称和编码。
 *
 * <p>新接入的数据源没有维护取值，「上海」「特来电」这类词只能从数据里认。本类以当前用户的权限读取维度取值，把命中的取值临时补进本次提问使用的模型，
 * 解析规则和未识别词检查保持不变：找不到的词仍会澄清，一个简称对应多个取值时请用户选择。
 */
public final class EntityLookup {
    private static final long BUDGET = TimeUnit.SECONDS.toNanos(6);
    private static final int MAX_DATASETS = 12;
    private static final int MAX_CHOICES = 6;
    private static final int MAX_WORD = 30;
    private static final Pattern UNREAD_WORD =
            Pattern.compile("\\p{IsHan}|.*(?:\\p{IsHan}{2}|[A-Za-z][A-Za-z0-9级类型档等]|[0-9]{4}).*");
    private static final Pattern EXCLUDE_SUFFIX =
            Pattern.compile("(?:扣除|去掉|剔除|排除|不计入|不包含?)[^，,。；;]{1,30}的(部分|记录)[？?。]?$");
    private static final Pattern HAN_ONLY = Pattern.compile("\\p{IsHan}+");

    private final QueryService queries;
    private final Today today;
    private final SemanticSearch search = new SemanticSearch();

    public EntityLookup(QueryService queries) {
        this.queries = queries;
        this.today = queries;
    }

    /**
     * @param model 补充了本次命中取值的模型；没有命中时就是原模型
     * @param clarify 简称有歧义时的追问
     */
    public record Found(SemanticModel model, ParseOutcome.@Nullable Clarify clarify) {}

    private record Match(String dimension, String value) {}

    /** 一个词命中的取值，只保留最可靠的一级。 */
    private record Word(String text, List<Match> matches, boolean confirm) {}

    public Found within(
            String question, SemanticModel model, List<String> datasets, Scope scope, Turn turn) {
        var hits = search.mentions(model, question, scope);
        String rest = blanked(question, hits, scope);
        List<Leftover.Word> unread = unread(rest);
        if (unread.isEmpty() && !qualified(question, hits, rest)) {
            return new Found(model, null);
        }
        Map<String, EntityNames> names = names(hits, unread, model, datasets, scope, turn);
        if (names.isEmpty()) {
            return new Found(model, null);
        }
        Map<String, Map<String, Set<String>>> found = new LinkedHashMap<>();
        for (Word word :
                words(
                        question,
                        unread,
                        hits,
                        names,
                        shortMatchNames(question, names, model),
                        sources(hits, model, datasets, scope, turn))) {
            ParseOutcome.Clarify ask = ambiguous(word, model);
            if (ask != null) {
                return new Found(model, ask);
            }
            for (Match m : word.matches()) {
                found.computeIfAbsent(m.dimension(), k -> new LinkedHashMap<>())
                        .computeIfAbsent(m.value(), k -> new LinkedHashSet<>())
                        .add(word.text());
            }
        }
        if (found.isEmpty()) {
            return new Found(model, null);
        }
        var builder = model.toBuilder();
        found.forEach((key, values) -> builder.putDimension(with(model, key, values)));
        return new Found(builder.build(), null);
    }

    private static Dimension with(SemanticModel model, String key, Map<String, Set<String>> found) {
        Dimension d = model.dimension(key).orElseThrow();
        List<DimensionValue> values = new ArrayList<>(d.values());
        found.forEach((value, words) ->
                values.add(
                        new DimensionValue(
                                value,
                                words.stream().filter(w -> !w.equalsIgnoreCase(value)).toList())));
        return new Dimension(
                d.key(), d.name(), d.synonyms(), d.domain(), d.type(), d.parent(), values);
    }

    /** 去掉指标、维度、时间和日常用语之后还没有解释的词。 */
    private static List<Leftover.Word> unread(String rest) {
        return Leftover.words(rest).stream()
                .filter(w -> UNREAD_WORD.matcher(w.text()).matches())
                .toList();
    }

    private String blanked(String question, List<SemanticSearch.Hit> hits, Scope scope) {
        StringBuilder rest = new StringBuilder(question);
        String lower = question.toLowerCase(Locale.ROOT);
        for (var hit : hits) {
            String text = hit.matchedText().toLowerCase(Locale.ROOT);
            for (int i = lower.indexOf(text); i >= 0; i = lower.indexOf(text, i + text.length())) {
                Conditions.blank(rest, i, i + text.length());
            }
        }
        return TimePhrases.without(rest.toString(), Day.of(today, scope));
    }

    // ------------------------------------------------------------------ values

    private record LookupTarget(Dataset ds, String dimension) {}

    private Map<String, EntityNames> names(
            List<SemanticSearch.Hit> hits,
            List<Leftover.Word> unread,
            SemanticModel model,
            List<String> datasets,
            Scope scope,
            Turn turn) {
        List<LookupTarget> targets = new ArrayList<>();
        for (Dataset ds : sources(hits, model, datasets, scope, turn)) {
            for (var field : ds.fields()) {
                String key = field.dimension();
                Dimension d = key == null ? null : model.dimension(key).orElse(null);
                // 已维护取值的维度以维护内容为准。
                if (d == null
                        || !d.values().isEmpty()
                        || !SemanticSearch.visible(model, d.domain(), scope)) {
                    continue;
                }
                targets.add(new LookupTarget(ds, d.key()));
            }
        }
        if (targets.isEmpty()) {
            return Map.of();
        }
        Map<String, Set<String>> values = new LinkedHashMap<>();
        boolean fileBound = targets.stream().anyMatch(t -> t.ds().questionFile());
        if (targets.size() == 1 || fileBound) {
            readSequential(targets, model, scope, unread, values);
        } else {
            readParallel(targets, model, scope, unread, values);
        }
        Map<String, EntityNames> out = new LinkedHashMap<>();
        values.forEach((key, found) -> {
            if (!found.isEmpty()) {
                String name = model.dimension(key).map(Dimension::name).orElse("");
                out.put(key, new EntityNames(name, List.copyOf(found)));
            }
        });
        return out;
    }

    /** 自由文本备注列允许完整取值精确命中，但未点名该列时不参与前缀/简称模糊匹配。 */
    private static Map<String, EntityNames> shortMatchNames(
            String question, Map<String, EntityNames> names, SemanticModel model) {
        String lower = question.toLowerCase(Locale.ROOT);
        Map<String, EntityNames> out = new LinkedHashMap<>();
        names.forEach((key, entity) -> {
            Dimension d = model.dimension(key).orElse(null);
            if (d != null
                    && IntentCatalogContext.isFreeTextNote(d.key(), d.name())
                    && !explicitlyMentionsDimension(lower, d)) {
                return;
            }
            out.put(key, entity);
        });
        return out;
    }

    private static boolean explicitlyMentionsDimension(String lowerQuestion, Dimension dim) {
        if (!dim.name().isBlank() && lowerQuestion.contains(dim.name().toLowerCase(Locale.ROOT))) {
            return true;
        }
        return dim.synonyms().stream()
                .filter(s -> !s.isBlank())
                .anyMatch(s -> lowerQuestion.contains(s.toLowerCase(Locale.ROOT)));
    }

    private void readSequential(
            List<LookupTarget> targets,
            SemanticModel model,
            Scope scope,
            List<Leftover.Word> unread,
            Map<String, Set<String>> values) {
        long start = System.nanoTime();
        for (LookupTarget t : targets) {
            if (System.nanoTime() - start > BUDGET) {
                break;
            }
            values.computeIfAbsent(t.dimension(), k -> new LinkedHashSet<>())
                    .addAll(read(t.dimension(), t.ds(), model, scope, unread));
        }
    }

    private void readParallel(
            List<LookupTarget> targets,
            SemanticModel model,
            Scope scope,
            List<Leftover.Word> unread,
            Map<String, Set<String>> values) {
        long deadline = System.nanoTime() + BUDGET;
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<List<String>>> futures = new ArrayList<>(targets.size());
            for (LookupTarget t : targets) {
                futures.add(
                        pool.submit(
                                OperationContext.callable(
                                        () -> read(t.dimension(), t.ds(), model, scope, unread))));
            }
            for (int i = 0; i < targets.size(); i++) {
                long remaining = deadline - System.nanoTime();
                if (remaining <= 0) {
                    cancelFrom(futures, i);
                    break;
                }
                try {
                    List<String> found = futures.get(i).get(remaining, TimeUnit.NANOSECONDS);
                    if (!found.isEmpty()) {
                        values.computeIfAbsent(
                                        targets.get(i).dimension(), k -> new LinkedHashSet<>())
                                .addAll(found);
                    }
                } catch (java.util.concurrent.TimeoutException e) {
                    cancelFrom(futures, i);
                    break;
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                } catch (java.util.concurrent.ExecutionException ignored) {
                    // 单个维度的取值读取失败不影响其他维度。
                }
            }
        }
    }

    private static void cancelFrom(List<Future<List<String>>> futures, int from) {
        for (int j = from; j < futures.size(); j++) {
            futures.get(j).cancel(true);
        }
    }

    private List<String> read(
            String dimension,
            Dataset ds,
            SemanticModel model,
            Scope scope,
            List<Leftover.Word> unread) {
        var all = queries.values(dimension, ds, model, scope, List.of()).orElse(null);
        if (all == null || all.complete()) {
            return all == null ? List.of() : all.values();
        }
        // 取值太多时只核对问题里出现过的写法，此时不支持简称。
        Set<String> parts = new LinkedHashSet<>();
        for (Leftover.Word w : unread) {
            String text = w.text();
            if (text.length() == 1) {
                parts.add(text);
            }
            for (int from = 0; from < text.length(); from++) {
                for (int to = from + 2; to <= Math.min(text.length(), from + MAX_WORD); to++) {
                    parts.add(text.substring(from, to));
                }
            }
        }
        return parts.isEmpty() || parts.size() > 500
                ? List.of()
                : queries.values(dimension, ds, model, scope, List.copyOf(parts))
                        .map(QueryService.DimensionValues::values)
                        .orElse(List.of());
    }

    /** 问题提到的指标所在的数据集；没有提到指标时看上一轮，再没有则看全部可见数据集。 */
    private static List<Dataset> sources(
            List<SemanticSearch.Hit> hits,
            SemanticModel model,
            List<String> datasets,
            Scope scope,
            Turn turn) {
        Collection<String> metrics =
                hits.stream()
                        .filter(h -> h.kind() == SemanticSearch.Kind.METRIC)
                        .map(SemanticSearch.Hit::key)
                        .toList();
        QuestionFrame previous = turn.previous();
        if (metrics.isEmpty() && previous != null) {
            metrics = previous.metrics();
        }
        Set<String> keys = new LinkedHashSet<>();
        metrics.forEach(m -> keys.addAll(model.datasetsOf(m)));
        return model.datasets().stream()
                .filter(d -> keys.isEmpty() || keys.contains(d.key()))
                .filter(d -> datasets.isEmpty() || datasets.contains(d.key()))
                .filter(d -> SemanticSearch.visible(model, d.domain(), scope))
                .limit(MAX_DATASETS)
                .toList();
    }

    // ------------------------------------------------------------------ matching

    private static List<Word> words(
            String question,
            List<Leftover.Word> unread,
            List<SemanticSearch.Hit> hits,
            Map<String, EntityNames> names,
            Map<String, EntityNames> shortNames,
            List<Dataset> sources) {
        List<Word> out = new ArrayList<>();
        StringBuilder left = new StringBuilder(" ".repeat(question.length()));
        unread.forEach(w -> left.replace(w.at(), w.at() + w.text().length(), w.text()));
        full(question, names, hits, left, out);
        single(question, unread, names, left, out);
        // 数据集名称里的词只认全称，不当作其他取值的简称。
        sources.forEach(ds -> SourceSubject.blank(ds, question, left));
        // 先保留完整取值。明确排除一组记录时，句尾的集合说明不能再作为另一个取值的简称。
        var suffix = EXCLUDE_SUFFIX.matcher(question);
        if (suffix.find()) {
            Conditions.blank(left, suffix.start(1), suffix.end(1));
        }
        int i = 0;
        while (i < left.length()) {
            int end = i;
            while (end < left.length() && !Character.isWhitespace(left.charAt(end))) {
                end++;
            }
            int next = i + 1;
            for (int to = Math.min(end, i + MAX_WORD); to - i >= 2; to--) {
                Word word =
                        whole(question, i, to)
                                ? shortened(question.substring(i, to), shortNames)
                                : null;
                if (word != null) {
                    Word longer = extended(question, i, to, shortNames);
                    if (longer != null) {
                        word = longer;
                        to = i + longer.text().length();
                    }
                }
                if (word != null) {
                    out.add(word);
                    next = to;
                    break;
                }
            }
            i = next;
        }
        return out;
    }

    /** 先认全称。全称可以跨过已识别的词，例如包含大区名的学校名称。 */
    private static void full(
            String question,
            Map<String, EntityNames> names,
            List<SemanticSearch.Hit> hits,
            StringBuilder left,
            List<Word> out) {
        String lower = question.toLowerCase(Locale.ROOT);
        Map<String, List<Match>> exact = new LinkedHashMap<>();
        names.forEach((dimension, entity) -> {
            for (String value : entity.values()) {
                if (value.length() >= 2 && lower.contains(value.toLowerCase(Locale.ROOT))) {
                    exact.computeIfAbsent(value.toLowerCase(Locale.ROOT), k -> new ArrayList<>())
                            .add(new Match(dimension, value));
                }
            }
        });
        exact.entrySet().stream()
                .sorted(
                        java.util.Comparator.comparingInt(
                                        (Map.Entry<String, List<Match>> e) -> e.getKey().length())
                                .reversed())
                .forEach(e -> {
                    int size = e.getKey().length();
                    boolean used = false;
                    for (int at = lower.indexOf(e.getKey());
                            at >= 0;
                            at = lower.indexOf(e.getKey(), at + size)) {
                        if (whole(question, at, at + size)
                                && (!left.substring(at, at + size).isBlank()
                                        || wider(e.getKey(), hits))) {
                            Conditions.blank(left, at, at + size);
                            used = true;
                        }
                    }
                    if (used) {
                        out.add(new Word(e.getKey(), e.getValue(), false));
                    }
                });
    }

    /** 单字取值只认独立成词的位置，连同相邻的虚词一起记下，避免命中其他词里的同一个字。 */
    private static void single(
            String question,
            List<Leftover.Word> unread,
            Map<String, EntityNames> names,
            StringBuilder left,
            List<Word> out) {
        for (Leftover.Word w : unread) {
            if (w.text().length() != 1) {
                continue;
            }
            List<Match> matches = new ArrayList<>();
            names.forEach((dimension, entity) ->
                    entity.exact(w.text()).forEach(v -> matches.add(new Match(dimension, v))));
            String said = matches.isEmpty() ? null : bounded(question, w.at());
            if (said != null) {
                out.add(new Word(said, matches, false));
                Conditions.blank(left, w.at(), w.at() + 1);
            }
        }
    }

    private static @Nullable String bounded(String question, int at) {
        if (at + 1 < question.length() && "的呢、".indexOf(question.charAt(at + 1)) >= 0) {
            return question.substring(at, at + 2);
        }
        return at > 0 && question.charAt(at - 1) == '看' ? question.substring(at - 1, at + 1) : null;
    }

    /** 「东院区」比已识别的「院区」更完整。 */
    private static boolean wider(String value, List<SemanticSearch.Hit> hits) {
        return hits.stream()
                        .map(h -> h.matchedText().toLowerCase(Locale.ROOT))
                        .noneMatch(t -> t.contains(value))
                && hits.stream()
                        .filter(h -> h.kind() == SemanticSearch.Kind.DIMENSION)
                        .map(h -> h.matchedText().toLowerCase(Locale.ROOT))
                        .anyMatch(value::contains);
    }

    private static boolean qualified(String question, List<SemanticSearch.Hit> hits, String rest) {
        return hits.stream()
                .filter(h -> h.kind() == SemanticSearch.Kind.DIMENSION)
                .mapToInt(h -> question.indexOf(h.matchedText()))
                .anyMatch(at -> at > 0 && ObjectNouns.single(rest, at));
    }

    /** 编码必须整段相同，「CZ0003」不能命中「CZ00031」。 */
    private static boolean whole(String text, int from, int to) {
        return !(from > 0 && code(text.charAt(from - 1)) && code(text.charAt(from)))
                && !(to < text.length() && code(text.charAt(to)) && code(text.charAt(to - 1)));
    }

    private static boolean code(char c) {
        return c < 128 && (Character.isLetterOrDigit(c) || c == '-' || c == '_');
    }

    /** 「华兴电子」里的电子也是行业名，已被单独识别。简称对应多个取值时，连同后面的字再认一次。 */
    private static @Nullable Word extended(
            String question, int from, int to, Map<String, EntityNames> names) {
        for (int end = Math.min(question.length(), to + 6); end > to; end--) {
            String text = question.substring(from, end);
            if (!HAN_ONLY.matcher(text).matches()) {
                continue;
            }
            List<Match> matches = new ArrayList<>();
            names.forEach((dimension, entity) ->
                    entity.values().stream()
                            .filter(v -> v.contains(text) || entity.shortened(text).contains(v))
                            .forEach(v -> matches.add(new Match(dimension, v))));
            if (!matches.isEmpty()) {
                return new Word(text, matches, false);
            }
        }
        return null;
    }

    private static @Nullable Word shortened(String text, Map<String, EntityNames> names) {
        List<Match> matches = new ArrayList<>();
        names.forEach((dimension, entity) ->
                entity.shortened(text).forEach(v -> matches.add(new Match(dimension, v))));
        if (!matches.isEmpty()) {
            return new Word(text, matches, false);
        }
        names.forEach((dimension, entity) ->
                entity.partial(text).forEach(v -> matches.add(new Match(dimension, v))));
        // 命中太多说明只是「有限公司」一类通用词。
        if (matches.isEmpty() || matches.size() > MAX_CHOICES) {
            return null;
        }
        return new Word(text, matches, text.length() < 3 || EntityNames.place(text));
    }

    private static ParseOutcome.@Nullable Clarify ambiguous(Word word, SemanticModel model) {
        Map<String, List<Match>> byDimension = new LinkedHashMap<>();
        word.matches()
                .forEach(m ->
                        byDimension.computeIfAbsent(m.dimension(), k -> new ArrayList<>()).add(m));
        boolean several = byDimension.values().stream().anyMatch(l -> l.size() > 1);
        if (!several && !word.confirm()) {
            return null;
        }
        List<String> values = word.matches().stream().map(Match::value).distinct().toList();
        String dims =
                String.join(
                        "、",
                        byDimension.keySet().stream()
                                .map(k -> FrameText.dimName(model, k))
                                .toList());
        String ask =
                values.size() == 1
                        ? "没有完全同名的取值，「"
                                + word.text()
                                + "」是指"
                                + dims
                                + "「"
                                + values.getFirst()
                                + "」吗？"
                        : "「" + word.text() + "」对应多个" + dims + "，你指的是哪一个？";
        return new ParseOutcome.Clarify(
                ask,
                "replace",
                word.text(),
                values.stream()
                        .limit(MAX_CHOICES)
                        .map(v -> new ParseOutcome.Clarify.Option(v, v))
                        .toList());
    }
}
