package io.staffos.agent;

import io.staffos.agent.nlq.QuestionParser;
import io.staffos.agent.route.Intent;
import io.staffos.agent.route.IntentPolicy;
import io.staffos.common.Scope;
import io.staffos.language.Vocabulary;
import io.staffos.semantic.model.Aggregation;
import io.staffos.semantic.model.Dataset;
import io.staffos.semantic.model.Dimension;
import io.staffos.semantic.model.Metric;
import io.staffos.semantic.model.SemanticModel;
import io.staffos.semantic.service.SemanticSearch;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/** 只投影本轮能使用的业务名称和口径。目录问答不编译查询，也不读取业务行。 */
final class ConversationCatalog {
    private static final Vocabulary LEXICON = Vocabulary.of("dialogue");

    private final SemanticModel model;
    private final Scope scope;
    private final List<Metric> metrics;
    private final List<Dataset> datasets;

    ConversationCatalog(SemanticModel model, Scope scope) {
        this.model = model;
        this.scope = scope;
        metrics =
                model.metrics().stream()
                        .filter(m -> SemanticSearch.queryable(model, m, scope))
                        .toList();
        var sources =
                metrics.stream()
                        .flatMap(m -> model.datasetsOf(m.key()).stream())
                        .collect(Collectors.toSet());
        datasets = model.datasets().stream().filter(d -> sources.contains(d.key())).toList();
    }

    private List<Metric> forDataset(Dataset ds) {
        return metrics.stream().filter(m -> model.datasetsOf(m.key()).contains(ds.key())).toList();
    }

    private List<String> dimensions(List<String> sources) {
        return model.dimensions().stream()
                .filter(d -> SemanticSearch.visible(model, d.domain(), scope))
                .filter(d ->
                        !sources.isEmpty()
                                && sources.stream()
                                        .allMatch(k ->
                                                model.dataset(k)
                                                        .flatMap(
                                                                ds -> ds.fieldForDimension(d.key()))
                                                        .filter(f ->
                                                                f.sensitivity()
                                                                        <= scope.clearance())
                                                        .isPresent()))
                .map(Dimension::name)
                .distinct()
                .toList();
    }

    private Map<String, Object> card(Dataset ds) {
        var members = forDataset(ds);
        return Map.of(
                "key",
                ds.key(),
                "name",
                ds.name(),
                "metrics",
                members.stream().map(Metric::name).toList(),
                "dimensions",
                dimensions(List.of(ds.key())),
                "selectable",
                members.stream().anyMatch(m -> model.datasetsOf(m.key()).size() == 1));
    }

    private String aggregate(Dataset ds, Aggregation agg, boolean english) {
        String field =
                ds.field(agg.field())
                        .map(Dataset.DatasetField::description)
                        .filter(d -> !d.isBlank())
                        .orElse(english ? "field" : "该字段");
        if (english) {
            return agg.fn().name() + "(" + field + ")";
        }
        return switch (agg.fn()) {
            case SUM -> field + "求和";
            case AVG -> field + "取平均值";
            case COUNT -> field + "计数";
            case COUNT_DISTINCT -> field + "去重计数";
            case MIN -> field + "取最小值";
            case MAX -> field + "取最大值";
        };
    }

    private String definition(Metric m) {
        return definition(m, false);
    }

    private String definition(Metric m, boolean english) {
        var c = model.caliber(Objects.requireNonNull(m.defaultCaliber())).orElseThrow();
        String calculation;
        if (c.isComposite()) {
            calculation =
                    Pattern.compile("[a-z][a-z0-9_]*")
                            .matcher(Objects.requireNonNull(c.expression()))
                            .replaceAll(token ->
                                    Matcher.quoteReplacement(
                                            metrics.stream()
                                                    .filter(x -> x.key().equals(token.group()))
                                                    .map(Metric::name)
                                                    .findFirst()
                                                    .orElse(english ? "related metric" : "关联指标")));
        } else {
            var ds = model.dataset(c.dataset()).orElseThrow();
            calculation =
                    c.isRatio()
                            ? aggregate(ds, Objects.requireNonNull(c.numerator()), english)
                                    + " ÷ "
                                    + aggregate(
                                            ds, Objects.requireNonNull(c.denominator()), english)
                            : aggregate(ds, Objects.requireNonNull(c.aggregation()), english);
        }
        if (c.additivity() == io.staffos.semantic.model.Enums.Additivity.SEMI_ADDITIVE) {
            calculation += english ? " (last value across periods)" : "，跨时间取期末值";
        }
        String unit = Objects.toString(m.unit(), "");
        String sources =
                datasets.stream()
                        .filter(ds -> model.datasetsOf(m.key()).contains(ds.key()))
                        .map(Dataset::name)
                        .collect(Collectors.joining(english ? ", " : "、"));
        if (english) {
            return m.name()
                    + " · Default definition v"
                    + c.version()
                    + (unit.isBlank() ? "" : " · " + unit)
                    + "\n"
                    + Objects.toString(m.description(), "")
                    + "\nCalculation: "
                    + calculation
                    + "\n"
                    + Objects.toString(c.scenario(), "")
                    + "\nSource: "
                    + sources;
        }
        return m.name()
                + " · 默认口径 v"
                + c.version()
                + (unit.isBlank() ? "" : " · " + unit)
                + "\n"
                + Objects.toString(m.description(), "")
                + "\n计算方式为"
                + calculation
                + "。"
                + Objects.toString(c.scenario(), "")
                + "\n数据来自"
                + sources
                + "。";
    }

    private static String names(List<String> items) {
        return items.isEmpty() ? "暂无" : String.join("、", items);
    }

    /** 试点答复只读取授权目录。定义内容沿用已发布原文，不翻译业务名称或发起推荐。 */
    Map<String, Object> local(IntentPolicy.Reply reply, String question) {
        var out = new LinkedHashMap<String, Object>();
        boolean en = reply.english();
        switch (reply.intent()) {
            case CHAT ->
                    out.put(
                            "text",
                            en
                                    ? "Hello! I can help you explore datasets and understand"
                                            + " metrics."
                                    : "你好！我可以帮你查找数据集、了解指标口径。");
            case HELP ->
                    out.put(
                            "text",
                            en
                                    ? "Use @ to select a dataset. Ask which metrics are available"
                                            + " or ask for a metric definition."
                                    : "输入 @ 限定数据集，可以先询问有哪些指标，或者查看某个指标的定义。");
            case DISCOVERY ->
                    list(
                            out,
                            datasets,
                            datasets.isEmpty()
                                    ? (en
                                            ? "No datasets are available in this scope."
                                            : "当前范围没有可用数据集。")
                                    : (en ? "Available datasets and metrics" : "当前可用数据集与指标"));
            case METADATA -> localDefinition(out, question, en);
            default ->
                    out.put(
                            "text",
                            en
                                    ? "No query was run. Ask for a metric definition or choose a"
                                            + " dataset to explore."
                                    : "本次未取数。可以询问指标定义，或指定数据集查看可用指标。");
        }
        return out;
    }

    private void localDefinition(Map<String, Object> out, String question, boolean english) {
        var hits = new SemanticSearch().mentions(model, question, scope);
        var choices =
                metrics.stream()
                        .filter(m ->
                                hits.stream()
                                        .anyMatch(h ->
                                                h.kind() == SemanticSearch.Kind.METRIC
                                                        && h.key().equals(m.key())))
                        .toList();
        if (choices.size() != 1) {
            out.put(
                    "text",
                    english
                            ? "Please specify one available metric to see its definition."
                            : "请指定一个当前可用的指标查看口径。");
            return;
        }
        var metric = choices.getFirst();
        var by = dimensions(model.datasetsOf(metric.key()));
        out.put("metric", metric.key());
        out.put(
                "text",
                definition(metric, english)
                        + (english
                                ? "\nDimensions: " + (by.isEmpty() ? "None" : String.join(", ", by))
                                : "\n可用维度为" + names(by) + "。"));
    }

    private List<String> prompts(List<Metric> options) {
        return options.stream().limit(4).map(m -> m.name() + "的口径是什么？").toList();
    }

    private void list(Map<String, Object> out, List<Dataset> selected, String title) {
        out.put("text", title);
        out.put("datasets", selected.stream().map(this::card).toList());
        if (selected.size() == 1) {
            out.put("dataset", selected.getFirst().key());
        }
    }

    static Map<String, Object> chat(String q) {
        Map<String, Object> out = new LinkedHashMap<>();
        String text =
                q.matches(".*(谢谢|多谢|辛苦).*")
                        ? "不客气！"
                        : q.matches(".*(再见|拜拜).*")
                                ? "再见，随时可以回来接着分析。"
                                : q.matches(LEXICON.expand(".*({{chat.social}}).*"))
                                        ? "我主要帮你找数据、理解指标和分析业务。想看看有哪些可用数据吗？"
                                        : q.matches(".*(好的|明白了|知道了).*")
                                                ? "好的，有需要可以继续问我。"
                                                : "你好，我是智析助手。可以帮你找数据、解释指标口径，也可以直接查数。";
        out.put("text", text);
        if (text.length() > 20) {
            out.put("prompts", List.of("有哪些可用的数据集？", "你能做什么？"));
        }
        return out;
    }

    Map<String, Object> reply(
            Intent intent,
            String q,
            String focus,
            String dataset,
            QuestionParser parser,
            String modelId) {
        Map<String, Object> out = new LinkedHashMap<>();
        if (intent == Intent.UNKNOWN || intent == Intent.HELP) {
            List<String> examples = new ArrayList<>(List.of("有哪些可用的数据集？"));
            if (!metrics.isEmpty()) {
                var name = metrics.getFirst().name();
                examples.add(name + "是怎么算的？");
                examples.add("上周" + name + "是多少？");
            }
            out.put(
                    "text",
                    intent == Intent.HELP
                            ? "我能帮你找数据、解释口径、查询趋势、分析变动原因和生成周报。输入 @ 可以限定数据集。"
                            : "你想先了解有哪些数据，还是直接查一个数字？也可以说说你关心的业务。");
            out.put("prompts", examples);
            return out;
        }
        if (metrics.isEmpty()) {
            out.put("text", "当前范围暂无可用指标。可以切换数据集，或联系管理员检查指标配置和权限。");
            return out;
        }
        var named = datasets.stream().filter(ds -> q.contains(ds.name())).toList();
        String subject = q;
        for (Dataset ds : named) {
            subject = subject.replace(ds.name(), "");
        }
        var hits = new SemanticSearch().mentions(model, subject, scope);
        var namedSources = named.stream().map(Dataset::key).toList();
        var mentioned =
                metrics.stream()
                        .filter(m ->
                                namedSources.isEmpty()
                                        || model.datasetsOf(m.key()).stream()
                                                .anyMatch(namedSources::contains))
                        .filter(m ->
                                hits.stream()
                                        .anyMatch(h ->
                                                h.kind() == SemanticSearch.Kind.METRIC
                                                        && h.key().equals(m.key())))
                        .toList();
        if (intent == Intent.DISCOVERY) {
            return discover(q, focus, parser, modelId, named, mentioned, !hits.isEmpty());
        }
        return describe(q, focus, dataset, named, mentioned);
    }

    private Map<String, Object> discover(
            String q,
            String focus,
            QuestionParser parser,
            String modelId,
            List<Dataset> named,
            List<Metric> mentioned,
            boolean matched) {
        Map<String, Object> out = new LinkedHashMap<>();
        if (!named.isEmpty()) {
            list(out, named, "这些数据集可用于问数。");
            return out;
        }
        boolean related = q.matches(LEXICON.expand(".*({{description.context}}).*"));
        if (related
                || !mentioned.isEmpty()
                || matched
                || !q.matches(LEXICON.expand(".*({{description.source}}).*"))) {
            String term =
                    LEXICON.pattern("catalog.filler")
                            .matcher(q)
                            .replaceAll("")
                            .replaceAll("[，。？? ]", "")
                            .strip();
            if (!mentioned.isEmpty()) {
                term = mentioned.getFirst().name();
            }
            if ((term.isBlank() || q.matches(".*(它|这个指标|该指标).*")) && !focus.isBlank()) {
                term = model.metric(focus).map(Metric::name).orElse("");
            }
            List<String> ranked = parser.recommend(term, model, scope, modelId);

            var suggestions =
                    metrics.stream()
                            .filter(m -> ranked.contains(m.key()) || mentioned.contains(m))
                            .sorted(java.util.Comparator.comparingInt(m -> ranked.indexOf(m.key())))
                            .toList();
            if (!suggestions.isEmpty()) {
                var sources =
                        suggestions.stream()
                                .flatMap(m -> model.datasetsOf(m.key()).stream())
                                .collect(Collectors.toSet());
                list(
                        out,
                        datasets.stream().filter(d -> sources.contains(d.key())).toList(),
                        "建议先了解"
                                + names(suggestions.stream().map(Metric::name).toList())
                                + "。可以点选口径，或限定数据集继续提问。");
                out.put("prompts", prompts(suggestions));
                return out;
            }
        }
        list(out, datasets, "当前范围有 " + datasets.size() + " 个可用数据集。选择后，后续提问会限定在所选数据里。");
        return out;
    }

    private static boolean reference(String q) {
        return q.matches(LEXICON.expand(".*({{description.pronoun}}).*"))
                || q.strip()
                        .matches(
                                LEXICON.expand(
                                        "(那|还有|还|都)?(能|可以|支持|可)?(按|从)?(哪些|什么|有哪些|有什么)?({{description.term}})({{description.question}})?[的吗呢？?。"
                                            + " ]*"));
    }

    private Map<String, Object> describe(
            String q, String focus, String dataset, List<Dataset> named, List<Metric> mentioned) {
        Map<String, Object> out = new LinkedHashMap<>();
        boolean reference = reference(q);
        boolean dims = q.matches(".*(维度|拆分|分组|按.+分析).*");
        boolean listing =
                q.matches(".*(哪些|什么|列表|字段|有哪些列).*(指标|字段|维度|列).*")
                        || q.matches(".*(指标|维度|字段)(有哪些|列表|呢)?[？?]?");
        if (named.isEmpty()
                && mentioned.isEmpty()
                && reference
                && !dataset.isBlank()
                && focus.isBlank()) {
            named = datasets.stream().filter(d -> dataset.equals(d.key())).toList();
        }
        if (!named.isEmpty() && mentioned.isEmpty()) {
            list(out, named, "可查看以下数据集的指标和维度。");
            return out;
        }
        if (mentioned.isEmpty() && reference && !focus.isBlank() && (dims || !listing)) {
            mentioned = metrics.stream().filter(m -> focus.equals(m.key())).toList();
        }
        if (mentioned.isEmpty()) {
            if (listing || dims) {
                list(out, datasets, "按数据集列出当前可用的指标和维度。");
            } else {
                out.put("text", "当前范围没有找到对应的指标。可以选择一个可用指标查看口径。");
                out.put("prompts", prompts(metrics));
            }
            return out;
        }
        if (mentioned.size() > 1) {
            out.put("text", "这里涉及多个指标，请选择要了解的口径。");
            out.put("prompts", prompts(mentioned));
            return out;
        }
        Metric m = mentioned.getFirst();
        out.put("metric", m.key());
        var by = dimensions(model.datasetsOf(m.key()));
        out.put(
                "text",
                dims
                        ? m.name() + " 可用的分组维度为" + names(by) + "。"
                        : definition(m) + "\n可用维度为" + names(by) + "。");
        out.put(
                "prompts",
                dims
                        ? List.of("上周" + m.name() + "是多少？")
                        : List.of(m.name() + "支持哪些维度？", "近30天" + m.name() + "趋势"));
        return out;
    }
}
