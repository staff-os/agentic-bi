package io.staffos.app.config;

import io.staffos.agent.nlq.ParseOutcome;
import io.staffos.agent.nlq.QuestionParser;
import io.staffos.agent.nlq.RuleBasedQuestionParser;
import io.staffos.app.intelligence.Discovery;
import io.staffos.app.intelligence.GraphIndex;
import io.staffos.app.intelligence.VectorIndex;
import io.staffos.common.Scope;
import io.staffos.query.QueryService;
import io.staffos.semantic.model.Hint;
import io.staffos.semantic.model.SemanticModel;
import io.staffos.semantic.service.SemanticRepository;
import io.staffos.semantic.service.SemanticSearch;
import java.util.Comparator;
import java.util.List;

/** 三组共用正式路由，简单词典只在测试中出现。 */
public final class EvaluationParsers {
    private EvaluationParsers() {}

    public static QuestionParser rules(
            ModelCatalog catalog, QueryService queries, Discovery discovery) {
        return new RoutedParser(catalog, queries, new RuleBasedQuestionParser(queries), discovery);
    }

    /** 公开题模型联调只接受回环端口，绝不复用平台凭据。 */
    public static QuestionParser model(
            ModelCatalog catalog,
            QueryService queries,
            Discovery discovery,
            int port,
            java.util.function.Consumer<String> trace) {
        String alias =
                switch (port) {
                    case 18507 -> "qwen3";
                    case 18508 -> "qwen3.8-flash-next-iq3_s";
                    default -> "qwen3-30b-a3b";
                };
        var real = new CompatibleLlmClient("http://127.0.0.1:" + port + "/v1", alias, "", 45, true);
        io.staffos.agent.nlq.LlmClient client =
                (system, user) -> {
                    try {
                        var answer = real.complete(system, user);
                        trace.accept(system.startsWith("你是中文业务表格") ? answer : "route");
                        return answer;
                    } catch (RuntimeException e) {
                        trace.accept("transport-error");
                        throw e;
                    }
                };
        var deployment =
                new io.staffos.agent.nlq.LlmQuestionParser(
                        client, queries, new RuleBasedQuestionParser(queries));
        return new RoutedParser(catalog, queries, deployment, discovery);
    }

    public static Discovery dictionary(
            SemanticRepository repository,
            VectorIndex vectors,
            GraphIndex graph,
            HintSettings settings) {
        return new Discovery(repository, vectors, graph) {
            @Override
            public ParseOutcome suggest(
                    ParseOutcome result,
                    String q,
                    SemanticModel model,
                    Scope scope,
                    boolean remote,
                    boolean fresh) {
                var baseline = super.suggest(result, q, model, scope, remote, fresh);
                if (!fresh
                        || !(result instanceof ParseOutcome.Clarify clarify)
                        || !"append".equals(clarify.kind())) {
                    return baseline;
                }
                record Word(String term, String name) {}
                String text = Hint.normalize(q);
                if (text.length() != q.strip().length()) {
                    return baseline;
                }
                var word =
                        settings.entries().stream()
                                .filter(h -> h.tenant().equals(scope.tenant()))
                                .filter(h ->
                                        model.metric(h.metric())
                                                .filter(m ->
                                                        SemanticSearch.queryable(model, m, scope))
                                                .isPresent())
                                .flatMap(h ->
                                        h.phrases().stream()
                                                .filter(text::contains)
                                                .map(t ->
                                                        new Word(
                                                                t,
                                                                model.metric(h.metric())
                                                                        .orElseThrow()
                                                                        .name())))
                                .max(Comparator.comparingInt(w -> w.term().length()));
                if (word.isEmpty()) {
                    return baseline;
                }
                var match = word.get();
                int at = text.indexOf(match.term());
                String span = q.strip().substring(at, at + match.term().length());
                return new ParseOutcome.Clarify(
                        clarify.question(),
                        "replace",
                        span,
                        List.of(new ParseOutcome.Clarify.Option(match.name(), match.name())));
            }
        };
    }
}
