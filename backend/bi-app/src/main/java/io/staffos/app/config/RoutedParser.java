package io.staffos.app.config;

import io.staffos.agent.nlq.ContextRecallBridge;
import io.staffos.agent.nlq.LlmQuestionParser;
import io.staffos.agent.nlq.ParseOutcome;
import io.staffos.agent.nlq.QuestionParser;
import io.staffos.agent.nlq.RuleBasedQuestionParser;
import io.staffos.agent.nlq.SemanticQueryContextPacker;
import io.staffos.agent.nlq.Turn;
import io.staffos.agent.route.Intent;
import io.staffos.common.Scope;
import io.staffos.query.QueryService;
import io.staffos.semantic.model.SemanticModel;
import java.util.List;

/** 每轮只读取一次路由配置。模型只做语义解析，取数和隔离审查沿用本地引擎。 */
final class RoutedParser implements QuestionParser {
    private final ModelCatalog catalog;
    private final QueryService queries;
    private final QuestionParser deployment;
    private final RuleBasedQuestionParser rules;

    private final io.staffos.app.intelligence.Discovery discovery;
    private final SemanticQueryContextPacker contextPacker;
    private final ContextRecallBridge recallBridge;

    RoutedParser(
            ModelCatalog catalog,
            QueryService queries,
            QuestionParser deployment,
            io.staffos.app.intelligence.Discovery discovery) {
        this(
                catalog,
                queries,
                deployment,
                discovery,
                new SemanticQueryContextPacker(),
                ContextRecallBridge.empty());
    }

    RoutedParser(
            ModelCatalog catalog,
            QueryService queries,
            QuestionParser deployment,
            io.staffos.app.intelligence.Discovery discovery,
            SemanticQueryContextPacker contextPacker,
            ContextRecallBridge recallBridge) {
        this.discovery = discovery;
        this.catalog = catalog;
        this.queries = queries;
        this.rules = new RuleBasedQuestionParser(queries);
        this.deployment = deployment;
        this.contextPacker = contextPacker;
        this.recallBridge = recallBridge;
    }

    @Override
    public ParseOutcome parse(String q, SemanticModel model, Scope scope) {
        return parse(q, model, scope, Turn.NEW, "", false);
    }

    @Override
    public ParseOutcome parse(String q, SemanticModel model, Scope scope, Turn turn) {
        return parse(q, model, scope, turn, "", false);
    }

    @Override
    public ParseOutcome parse(
            String q,
            SemanticModel model,
            Scope scope,
            Turn turn,
            String modelId,
            boolean analysis) {
        var settings = catalog.read(scope.tenant()).settings();
        var routing = catalog.options(settings).routing();
        String primary =
                modelId.isEmpty() ? (analysis ? routing.analysis() : routing.query()) : modelId;
        catalog.requireActive(settings, primary);
        if (primary.equals(ModelCatalog.RULES) || turn.choice() != null) {
            var parsed = label(rules.parse(q, model, scope, turn), "规则引擎");
            return turn.choice() != null
                    ? parsed
                    : discovery.suggest(
                            parsed, q, model, scope, false, turn.previous() == null && !analysis);
        }
        var outcome = parser(settings, primary, scope).parse(q, model, scope, turn);
        if (accepted(outcome)) {
            return label(outcome, name(settings, primary));
        }
        if (outcome instanceof ParseOutcome.Clarify c && !"append".equals(c.kind())) {
            return outcome;
        }
        String backup = routing.fallback();
        if (!backup.equals(primary) && !backup.equals(ModelCatalog.RULES)) {
            outcome = parser(settings, backup, scope).parse(q, model, scope, turn);
            if (accepted(outcome)) {
                return label(outcome, name(settings, backup) + "（备用）");
            }
        }
        return discovery.suggest(
                label(outcome, "规则引擎"),
                q,
                model,
                scope,
                true,
                turn.previous() == null && !analysis);
    }

    @Override
    public Intent classify(String question, Scope scope, String modelId) {
        var settings = catalog.read(scope.tenant()).settings();
        String id = modelId.isEmpty() ? catalog.options(settings).routing().query() : modelId;
        catalog.requireActive(settings, id);
        if (ModelCatalog.RULES.equals(id)) {
            return Intent.UNKNOWN;
        }
        return parser(settings, id, scope).classify(question, scope, id);
    }

    @Override
    public List<String> recommend(String text, SemanticModel model, Scope scope, String modelId) {
        var settings = catalog.read(scope.tenant()).settings();
        String id = modelId.isEmpty() ? catalog.options(settings).routing().query() : modelId;
        return discovery.recommend(model, scope, text, !ModelCatalog.RULES.equals(id));
    }

    @Override
    public java.util.Optional<ParseOutcome> table(
            String text, SemanticModel model, Scope scope, String dataset, String modelId) {
        var settings = catalog.read(scope.tenant()).settings();
        String primary = modelId.isEmpty() ? catalog.options(settings).routing().query() : modelId;
        catalog.requireActive(settings, primary);
        if (ModelCatalog.RULES.equals(primary)) {
            return java.util.Optional.empty();
        }
        return parser(settings, primary, scope)
                .table(text, model, scope, dataset, primary)
                .map(result -> label(result, name(settings, primary)));
    }

    private static boolean accepted(ParseOutcome result) {
        return result instanceof ParseOutcome.Understood u
                && ("model".equals(u.source()) || u.source().startsWith("verified:"));
    }

    private static ParseOutcome label(ParseOutcome result, String name) {
        if (result instanceof ParseOutcome.Understood u) {
            return new ParseOutcome.Understood(
                    u.query(),
                    u.frame(),
                    u.source(),
                    u.followUp(),
                    u.source().startsWith("verified:") ? "已验证查询" : name);
        }
        return result;
    }

    private static String name(ModelCatalog.Settings settings, String id) {
        return ModelCatalog.ENV.equals(id) ? "部署模型" : ModelCatalog.find(settings, id).name();
    }

    private QuestionParser parser(ModelCatalog.Settings settings, String id, Scope scope) {
        if (ModelCatalog.ENV.equals(id)) {
            return deployment;
        }
        return new LlmQuestionParser(
                catalog.measured(scope.tenant(), ModelCatalog.find(settings, id)),
                queries,
                rules,
                contextPacker,
                recallBridge);
    }
}
