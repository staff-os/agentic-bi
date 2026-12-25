package io.staffos.agent;

import io.staffos.agent.nlq.QuestionParser;
import io.staffos.agent.route.Intent;
import io.staffos.common.Scope;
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

    private String aggregate(Dataset ds, Aggregation agg) {
        String field =
                ds.field(agg.field())
                        .map(Dataset.DatasetField::description)
                        .filter(d -> !d.isBlank())
                        .orElse("该字段");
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
                                                    .orElse("关联指标")));
        } else {
            var ds = model.dataset(c.dataset()).orElseThrow();
            calculation =
                    c.isRatio()
                            ? aggregate(ds, Objects.requireNonNull(c.numerator()))
                                    + " ÷ "
                                    + aggregate(ds, Objects.requireNonNull(c.denominator()))
                            : aggregate(ds, Objects.requireNonNull(c.aggregation()));
        }
        if (c.additivity() == io.staffos.semantic.model.Enums.Additivity.SEMI_ADDITIVE) {
            calculation += "，跨时间取期末值";
        }
        String unit = Objects.toString(m.unit(), "");
        String sources =
                datasets.stream()
                        .filter(ds -> model.datasetsOf(m.key()).contains(ds.key()))
                        .map(Dataset::name)
                        .collect(Collectors.joining("、"));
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
                                : q.matches(".*(天气|讲个笑话|写首诗|聊聊天|陪我聊|星期几|几点了).*")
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
        boolean related = q.matches(".*(关联|相关|推荐|入手|业务|情况|销售|转化|退款|库存|订单|交易|用什么|用哪些).*");
        if (related
                || !mentioned.isEmpty()
                || matched
                || !q.matches(".*(数据集|数据源|哪些数据|什么数据|可用数据|能查什么|可以查什么|哪些表|数据目录).*")) {
            String term =
                    q.replaceAll("我想|了解一下|有哪些|有什么|推荐|可用的?|数据集|指标|相关的?|关联的?|情况|可以看|公司|[，。？? ]", "")
                            .strip();
            if (!mentioned.isEmpty()) {
                term = mentioned.getFirst().name();
            }
            if ((term.isBlank() || q.matches(".*(它|这个指标|该指标).*")) && !focus.isBlank()) {
                term = model.metric(focus).map(Metric::name).orElse("");
            }
            if (term.contains("销售") && !term.contains("销售额")) {
                term += " 销售额";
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
        return q.matches(".*(这个|这张|这份|它|刚才|上面|上述|该指标|该数据集).*")
                || q.strip()
                        .matches(
                                "(那|还有|还|都)?(能|可以|支持|可)?(按|从)?(哪些|什么|有哪些|有什么)?(维度|指标|字段|口径|单位|怎么|如何|是怎么)(分析|拆分|分组|计算|统计|算|有哪些|是什么)?[的吗呢？?。"
                                    + " ]*");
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
