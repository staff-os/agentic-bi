package io.staffos.agent;

import io.staffos.agent.nlq.ParseOutcome;
import io.staffos.agent.nlq.ParseOutcome.Clarify;
import io.staffos.agent.nlq.ParseOutcome.Clarify.Option;
import io.staffos.agent.nlq.QueryRequirements;
import io.staffos.agent.nlq.RuleBasedQuestionParser;
import io.staffos.common.BiException;
import io.staffos.common.Scope;
import io.staffos.language.Vocabulary;
import io.staffos.query.QueryService;
import io.staffos.semantic.model.SemanticModel;
import io.staffos.semantic.service.SemanticSearch;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import org.jspecify.annotations.Nullable;

/** 在展示和选择时用同一套规则核对指标改问。试编译只使用当前可见的模型。 */
record MetricChoices(
        String message,
        SemanticModel model,
        Scope scope,
        RuleBasedQuestionParser rules,
        QueryService queries) {
    private static final Vocabulary LEXICON = Vocabulary.of("edit");

    Clarify offer(Clarify c) {
        if (!"append".equals(c.kind())
                || c.modelMayAnswer()
                || c.options().isEmpty()
                || !message.strip().equals(c.text())) {
            return c;
        }
        if (message.length() > 300) {
            return revise(c);
        }
        var named = namedDataset(c);
        if (named != null) {
            return named;
        }
        var needs = rules.needs(message, model, scope);
        if (needs == null) {
            // 已经有指标时，追加另一个指标不能回答分母或筛选条件的问题。
            return revise(c);
        }
        String word = rules.unknownMeasure(message, model, scope);
        if (word != null
                && model.metrics().stream()
                        .anyMatch(m ->
                                (word.equals(m.name()) || m.synonyms().contains(word))
                                        && !SemanticSearch.queryable(model, m, scope))) {
            return revise(c);
        }
        var options = new ArrayList<Option>();
        for (var option : c.options()) {
            String text =
                    word == null
                            ? message.strip() + "的" + option.value()
                            : substitute(word, option.value());
            var parsed = validate(text, option.value(), word, needs);
            if (parsed == null) {
                continue;
            }
            if (word == null) {
                options.add(option);
            } else {
                var q = parsed.query();
                boolean scoped = !q.dimensions().isEmpty() || q.filters() != null;
                options.add(new Option(scoped ? text : option.label(), text));
            }
        }
        if (options.isEmpty()) {
            return revise(c);
        }
        if (word == null) {
            return new Clarify(
                    c.question(), c.kind(), c.text(), options, false, c.recall(), c.reason());
        }
        return new Clarify(
                "没有识别到「" + word + "」。请选择要看的指标，确认后将按新口径查询。",
                "replace",
                message,
                options,
                false,
                c.recall(),
                c.reason());
    }

    /** 数据集全名中可能含有维度名。仅当指标唯一归属该来源时才可把来源从问句中拿出来。 */
    private @Nullable Clarify namedDataset(Clarify c) {
        var matches =
                model.datasets().stream()
                        .filter(ds -> !ds.name().isBlank() && message.startsWith(ds.name()))
                        .filter(ds -> SemanticSearch.visible(model, ds.domain(), scope))
                        .toList();
        if (matches.size() != 1) {
            return null;
        }
        var source = matches.getFirst();
        String rest = message.substring(source.name().length()).strip().replaceFirst("的?数据$", "");
        if (rest.isBlank()) {
            return null;
        }
        var needs = rules.needs(rest, model, scope);
        if (needs == null || needs.unread()) {
            return null;
        }
        var options = new ArrayList<Option>();
        for (var candidate : c.options()) {
            String question = rest + "的" + candidate.value();
            var parsed = validate(question, candidate.value(), null, needs);
            if (parsed != null
                    && model.datasetsOf(parsed.frame().metrics().getFirst())
                            .equals(List.of(source.key()))) {
                options.add(new Option(candidate.label(), question));
            }
        }
        if (options.isEmpty()) {
            return revise(c);
        }
        return new Clarify(
                "你想看「" + source.name() + "」中的哪个指标？",
                "replace",
                message,
                options,
                false,
                c.recall(),
                c.reason());
    }

    /** 长度缩短不代表分组被删除。仅放行能按原位重新构造并试编译的指标替换。 */
    boolean replays(String text) {
        if (message.length() > 300 || text.length() > 200) {
            return false;
        }
        var word = rules.unknownMeasure(message, model, scope);
        if (word == null) {
            return false;
        }
        var needs = rules.needs(message, model, scope);
        if (needs == null) {
            return false;
        }
        for (var metric : model.metrics()) {
            if (text.contains(metric.name())
                    && substitute(word, metric.name()).equals(text)
                    && validate(text, metric.name(), word, needs) != null) {
                return true;
            }
        }
        return false;
    }

    /** 时间、分组、筛选、排名、比较与分析意图仍然保留在原位，仅去掉末尾语气。 */
    private String substitute(String word, String metric) {
        int at = message.indexOf(word);
        String before = message.substring(0, at);
        if (!before.isEmpty()
                && !before.matches(LEXICON.expand(".*(?:{{choice.verb}}|[，,\\s])$"))) {
            before += "的";
        }
        String after =
                message.substring(at + word.length())
                        .replaceFirst(LEXICON.expand("(?:{{choice.ending}})?[？?。！!\\s]*$"), "");
        return before + metric + after;
    }

    private ParseOutcome.@Nullable Understood validate(
            String text,
            String metric,
            @Nullable String word,
            RuleBasedQuestionParser.Needs needs) {
        if (text.equals(message) || text.length() > 200) {
            return null;
        }
        try {
            var parsed = rules.frame(text, model, scope);
            if (!(parsed instanceof ParseOutcome.Understood)
                    || !(OutputRequirements.check(
                                    text,
                                    DatasetPicker.confirmGrain(text, parsed),
                                    model,
                                    queries.today())
                            instanceof ParseOutcome.Understood u)
                    || u.frame().metrics().size() != 1
                    || model.metric(u.frame().metrics().getFirst())
                            .filter(m ->
                                    m.name().equals(metric)
                                            && SemanticSearch.queryable(model, m, scope))
                            .isEmpty()
                    || QueryRequirements.problem(message, u.query(), model, queries.today())
                            != null) {
                return null;
            }
            if (word != null && word.matches(".*(?:率$|(?:多少|几成)(?:变成|转成|转化为|成为).*)")) {
                var selected = model.metric(u.frame().metrics().getFirst()).orElseThrow();
                if (!"percent".equalsIgnoreCase(selected.format())
                        && !selected.unit().matches("[%％‰]")) {
                    return null;
                }
            }
            var used = new HashSet<>(u.frame().dimensions());
            used.addAll(u.frame().filtered());
            if (!used.equals(needs.dimensions())) {
                return null;
            }
            queries.compile(u.query(), model, scope);
            return u;
        } catch (BiException ignored) {
            return null;
        }
    }

    private Clarify revise(Clarify c) {
        return new Clarify(
                c.question().replace("请先选一个指标，再调整条件。", "") + "请编辑原问题，核对指标和条件。",
                "revise",
                message,
                List.of(),
                false,
                c.recall(),
                c.reason());
    }
}
