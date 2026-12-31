package io.staffos.app.config;

import io.staffos.agent.AgentService;
import io.staffos.agent.AttributionGraph;
import io.staffos.agent.QuestionService;
import io.staffos.agent.Reviews;
import io.staffos.agent.SessionStore;
import io.staffos.agent.VerifiedQuestionService;
import io.staffos.agent.event.SessionEventStore;
import io.staffos.agent.memory.AnswerFeedbackStore;
import io.staffos.agent.memory.SavedQuestionStore;
import io.staffos.agent.nlq.ContextRecallBridge;
import io.staffos.agent.nlq.LlmQuestionParser;
import io.staffos.agent.nlq.QuestionCheck;
import io.staffos.agent.nlq.QuestionParser;
import io.staffos.agent.nlq.RuleBasedQuestionParser;
import io.staffos.agent.nlq.SemanticQueryContextPacker;
import io.staffos.agent.nlq.SpringAiLlmClient;
import io.staffos.agent.plan.PlanExecutor;
import io.staffos.agent.route.IntentRouter;
import io.staffos.agent.tool.DrilldownTool;
import io.staffos.agent.tool.EventMatcher;
import io.staffos.agent.tool.EventRecallTool;
import io.staffos.agent.tool.LayeredDrillTool;
import io.staffos.agent.tool.MetricChangeTool;
import io.staffos.agent.tool.MetricPartsTool;
import io.staffos.agent.tool.SemanticQueryTool;
import io.staffos.agent.tool.SqlExploreTool;
import io.staffos.agent.tool.ToolBox;
import io.staffos.agent.tool.WriteReportTool;
import io.staffos.evolution.CaliberReviews;
import io.staffos.evolution.EvolutionService;
import io.staffos.evolution.SettlementCardStore;
import io.staffos.governance.limits.ResourceLimits;
import io.staffos.query.QueryService;
import io.staffos.query.gateway.SqlGateway;
import io.staffos.query.time.TimeResolver;
import io.staffos.review.ReviewAgent;
import io.staffos.review.ReviewRules;
import io.staffos.semantic.service.CaliberGovernance;
import io.staffos.semantic.service.DependentAssetProvider;
import io.staffos.semantic.service.SemanticRepository;
import io.staffos.skill.BuiltinTools;
import io.staffos.skill.SkillRegistry;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Skills, tools, the agent and the evolution center. */
@Configuration
public class AgentConfig {
    private final io.staffos.app.intelligence.QueryPilots pilots;

    public AgentConfig(io.staffos.app.intelligence.QueryPilots pilots) {
        this.pilots = pilots;
    }

    @Bean
    BuiltinTools builtinTools() {
        return new BuiltinTools();
    }

    @Bean
    SkillRegistry skillRegistry(BuiltinTools tools) {
        return new SkillRegistry(SkillRegistry.loadClasspath(), tools);
    }

    @Bean
    ToolBox toolBox(
            BuiltinTools tools,
            QueryService queries,
            SqlGateway gateway,
            SemanticRepository semantics,
            TimeResolver time,
            io.staffos.query.acl.PermissionEngine permissions,
            PlatformProperties props) {
        PlatformProperties.Analysis a = analysis(props);
        return new ToolBox(
                tools,
                List.of(
                        new SemanticQueryTool(queries),
                        new MetricChangeTool(queries, a.ratioThreshold(), a.pointThreshold()),
                        new DrilldownTool(semantics, queries),
                        new LayeredDrillTool(semantics, queries, a.ratioThreshold()),
                        new MetricPartsTool(semantics, queries),
                        new EventRecallTool(semantics, time, permissions),
                        new WriteReportTool(),
                        new SqlExploreTool(gateway)));
    }

    /** Virtual threads for plan nodes and background turns. */
    @Bean(destroyMethod = "close")
    ExecutorService agentExecutor() {
        return Executors.newVirtualThreadPerTaskExecutor();
    }

    @Bean
    SemanticQueryContextPacker semanticQueryContextPacker() {
        return new SemanticQueryContextPacker();
    }

    @Bean
    QuestionParser questionParser(
            PlatformProperties props,
            ObjectProvider<ChatClient.Builder> chat,
            QueryService queries,
            ModelCatalog models,
            io.staffos.app.intelligence.Discovery discovery,
            io.staffos.app.intelligence.OntologyEnrichmentService enrichment,
            SemanticQueryContextPacker contextPacker,
            @org.springframework.beans.factory.annotation.Value("${BI_LLM_EXAMPLE_TENANTS:}")
                    String exampleTenants,
            @org.springframework.beans.factory.annotation.Value("${BI_LLM_QWEN3_FAST:false}")
                    boolean fastQwen) {
        ContextRecallBridge recallBridge =
                new ContextRecallBridge() {
                    @Override
                    public List<String> multilingual(
                            io.staffos.semantic.model.SemanticModel model,
                            io.staffos.common.Scope scope,
                            String text) {
                        if (pilots.current(scope.tenant()).language()
                                != io.staffos.agent.nlq.MultilingualQueries.Mode.ACTIVE) {
                            return List.of();
                        }
                        return io.staffos.agent.nlq.MultilingualQueries.recall(text, model, scope);
                    }

                    @Override
                    public boolean allowsExample(
                            io.staffos.semantic.model.SemanticModel model,
                            io.staffos.common.Scope scope,
                            io.staffos.query.protocol.SemanticQuery query) {
                        if (java.util.Arrays.stream(exampleTenants.split(","))
                                .map(String::strip)
                                .noneMatch(scope.tenant()::equals)) {
                            return false;
                        }
                        queries.compile(query, model, scope);
                        return true;
                    }

                    @Override
                    public List<String> recommendMetrics(
                            io.staffos.semantic.model.SemanticModel model,
                            io.staffos.common.Scope scope,
                            String question) {
                        return discovery.recommend(model, scope, question, false);
                    }

                    @Override
                    public java.util.Map<String, String> fallbackNotes(
                            io.staffos.semantic.model.SemanticModel model,
                            io.staffos.common.Scope scope,
                            java.util.Set<String> dimensionKeys) {
                        return enrichment.fallbackNotesForDimensions(model, scope, dimensionKeys);
                    }
                };
        return new RoutedParser(
                models,
                queries,
                deploymentParser(props, chat, queries, contextPacker, recallBridge, fastQwen),
                discovery,
                contextPacker,
                recallBridge);
    }

    private static QuestionParser deploymentParser(
            PlatformProperties props,
            ObjectProvider<ChatClient.Builder> chat,
            QueryService queries,
            SemanticQueryContextPacker contextPacker,
            ContextRecallBridge recallBridge,
            boolean fastQwen) {
        RuleBasedQuestionParser rules = new RuleBasedQuestionParser(queries);
        var llm = props.llm();
        if (llm != null && llm.enabled() && !llm.baseUrl().isBlank()) {
            return new LlmQuestionParser(
                    new CompatibleLlmClient(
                            llm.baseUrl(),
                            llm.model(),
                            llm.apiKey(),
                            llm.timeoutSeconds(),
                            fastQwen),
                    queries,
                    rules,
                    contextPacker,
                    recallBridge);
        }
        ChatClient.Builder builder = chat.getIfAvailable();
        if (props.llm() != null && props.llm().enabled() && builder != null) {
            return new LlmQuestionParser(
                    new SpringAiLlmClient(builder.build()),
                    queries,
                    rules,
                    contextPacker,
                    recallBridge);
        }
        if (llm != null && llm.enabled()) {
            throw new IllegalArgumentException(
                    "启用模型需要配置 BI_LLM_BASE_URL 和 BI_LLM_MODEL 或提供 ChatClient");
        }
        return rules;
    }

    @Bean
    PlanExecutor planExecutor(ToolBox tools, ExecutorService agentExecutor, ResourceLimits limits) {
        return new PlanExecutor(
                tools, agentExecutor, limits.maxQueryTimeout().plus(Duration.ofSeconds(30)));
    }

    /** 图谱辅助归因，统计中不记录指标、问句和用户。 */
    @Bean
    AttributionGraph attributionGraph(
            GraphAttributionSettings settings,
            QueryService queries,
            TimeResolver time,
            io.staffos.query.acl.PermissionEngine permissions,
            io.micrometer.core.instrument.MeterRegistry meters) {
        return new AttributionGraph(
                settings.mode(),
                new EventMatcher(permissions, time),
                queries,
                outcome ->
                        meters.counter(
                                        "bi.graph.attribution.plans",
                                        "mode",
                                        settings.mode().name().toLowerCase(java.util.Locale.ROOT),
                                        "outcome",
                                        outcome.name().toLowerCase(java.util.Locale.ROOT))
                                .increment());
    }

    private static PlatformProperties.Analysis analysis(PlatformProperties props) {
        return props.analysis() == null
                ? new PlatformProperties.Analysis(0.03, 0.002)
                : props.analysis();
    }

    /** 每次归因逻辑检查计一次，有问题时按检查项另计。不含指标名、问句和用户。 */
    private static Reviews.Observer counted(io.micrometer.core.instrument.MeterRegistry meters) {
        return (entry, mode, found) -> {
            String from = entry.name().toLowerCase(java.util.Locale.ROOT);
            String used = mode.name().toLowerCase(java.util.Locale.ROOT);
            meters.counter(
                            "bi.review.structure",
                            "entry",
                            from,
                            "mode",
                            used,
                            "result",
                            found.findings().isEmpty() ? "sound" : "problem")
                    .increment();
            found.findings().stream()
                    .map(f -> f.check().name().toLowerCase(java.util.Locale.ROOT))
                    .distinct()
                    .forEach(check ->
                            meters.counter(
                                            "bi.review.structure.problems",
                                            "entry",
                                            from,
                                            "mode",
                                            used,
                                            "check",
                                            check)
                                    .increment());
        };
    }

    /** 归因的增补与审查：显著性门槛与指标对比工具一致，由审查自己持有。 */
    record AttributionSetup(
            AttributionGraph graph,
            ReviewAgent reviewer,
            Reviews.Mode mode,
            Reviews.Observer observer) {}

    @Bean
    AttributionSetup attributionSetup(
            AttributionGraph graph,
            PlatformProperties props,
            ReviewSettings review,
            io.micrometer.core.instrument.MeterRegistry meters) {
        PlatformProperties.Analysis a = analysis(props);
        var rules =
                new ReviewRules(
                        ReviewRules.DEFAULTS.tolerance(), a.ratioThreshold(), a.pointThreshold());
        return new AttributionSetup(
                graph, new ReviewAgent(rules), review.structure(), counted(meters));
    }

    @Bean
    AgentService agentService(
            AttributionSetup attribution,
            SemanticRepository semantics,
            QueryService queries,
            QuestionParser parser,
            SkillRegistry skills,
            PlanExecutor planExecutor,
            SessionEventStore events,
            SessionStore sessions,
            Clock clock) {
        var service =
                new AgentService(
                        semantics,
                        queries,
                        parser,
                        skills,
                        planExecutor,
                        attribution.reviewer(),
                        events,
                        sessions,
                        clock);
        service.reviewing(attribution.mode(), attribution.observer());
        service.multilingual(tenant -> pilots.current(tenant).language());
        service.useAttributionGraph(attribution.graph());
        return service;
    }

    @Bean
    QuestionCheck questionCheck(
            AgentService service,
            io.micrometer.core.instrument.MeterRegistry meters,
            @org.springframework.beans.factory.annotation.Value("${BI_QUERY_CHECK:SHADOW}")
                    QuestionCheck.Mode mode) {
        var check =
                new QuestionCheck(
                        mode,
                        result ->
                                meters.counter(
                                                "bi.question.check",
                                                "mode",
                                                mode.name(),
                                                "result",
                                                result.name())
                                        .increment(),
                        (aspect, status) ->
                                meters.counter(
                                                "bi.question.requirement",
                                                "mode",
                                                mode.name(),
                                                "aspect",
                                                aspect.name(),
                                                "status",
                                                status.name())
                                        .increment());
        service.languageObserver((lang, result) ->
                meters.counter("bi.question.multilingual", "mode", lang, "result", result)
                        .increment());
        service.queryChecks(check);
        return check;
    }

    @Bean
    AgentService.GoalResponder goalResponder(
            AgentService agent, io.staffos.app.intelligence.GoalReferences goals) {
        AgentService.GoalResponder handler = goals::answer;
        agent.goals(handler);
        return handler;
    }

    /** 问题涉及尚未关联的表时，给数据管理员的建议。启动时接入问数服务。 */
    @Bean
    io.staffos.agent.RelationAdvice relationAdvice(
            AgentService agent, io.staffos.modeling.ModelingService modeling) {
        io.staffos.agent.RelationAdvice advice =
                (scope, datasets, question) ->
                        io.staffos.modeling.RelationHints.text(
                                modeling.relationHints(scope, datasets, question));
        agent.advise(advice);
        return advice;
    }

    @Bean
    QuestionService questionService(
            AgentService agent,
            SessionEventStore events,
            SavedQuestionStore saved,
            AnswerFeedbackStore feedback,
            Clock clock) {
        return new QuestionService(agent, events, saved, feedback, clock);
    }

    @Bean
    VerifiedQuestionService verifiedQuestionService(
            SemanticRepository semantics,
            QueryService queries,
            QuestionParser parser,
            SkillRegistry skills,
            AnswerFeedbackStore feedback,
            SessionEventStore events,
            Clock clock) {
        return new VerifiedQuestionService(
                semantics, queries, parser, new IntentRouter(skills), feedback, events, clock);
    }

    @Bean
    CaliberGovernance caliberGovernance(
            SemanticRepository semantics, List<DependentAssetProvider> assets) {
        // Dashboards (and later subscriptions) register here so metric impact lists them.
        return new CaliberGovernance(semantics, assets);
    }

    @Bean
    EvolutionService evolutionService(
            SemanticRepository semantics,
            CaliberReviews reviews,
            SettlementCardStore cards,
            QueryService queries,
            Clock clock) {
        return new EvolutionService(semantics, reviews, cards, queries, clock);
    }
}
