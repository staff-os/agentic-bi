package io.staffos.app.config;

import io.staffos.agent.AgentService;
import io.staffos.agent.QuestionService;
import io.staffos.agent.SessionStore;
import io.staffos.agent.VerifiedQuestionService;
import io.staffos.agent.event.SessionEventStore;
import io.staffos.agent.memory.AnswerFeedbackStore;
import io.staffos.agent.memory.SavedQuestionStore;
import io.staffos.agent.nlq.LlmQuestionParser;
import io.staffos.agent.nlq.QuestionParser;
import io.staffos.agent.nlq.RuleBasedQuestionParser;
import io.staffos.agent.nlq.SpringAiLlmClient;
import io.staffos.agent.plan.PlanExecutor;
import io.staffos.agent.route.IntentRouter;
import io.staffos.agent.tool.DrilldownTool;
import io.staffos.agent.tool.EventRecallTool;
import io.staffos.agent.tool.MetricChangeTool;
import io.staffos.agent.tool.SemanticQueryTool;
import io.staffos.agent.tool.SqlExploreTool;
import io.staffos.agent.tool.ToolBox;
import io.staffos.agent.tool.WriteReportTool;
import io.staffos.evolution.AskedQuestions;
import io.staffos.evolution.EvolutionService;
import io.staffos.evolution.FeedbackSignals;
import io.staffos.evolution.ProposalMiner;
import io.staffos.evolution.ProposalStore;
import io.staffos.evolution.SemanticCheck;
import io.staffos.evolution.WordChoices;
import io.staffos.governance.limits.ResourceLimits;
import io.staffos.guidance.UsageRuleService;
import io.staffos.metrics.MetricChangeStore;
import io.staffos.metrics.MetricService;
import io.staffos.query.QueryService;
import io.staffos.query.gateway.SqlGateway;
import io.staffos.query.time.TimeResolver;
import io.staffos.review.ReviewAgent;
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
    PlatformProperties.Analysis a =
        props.analysis() == null ? new PlatformProperties.Analysis(0.03, 0.002) : props.analysis();
    return new ToolBox(
        tools,
        List.of(
            new SemanticQueryTool(queries),
            new MetricChangeTool(queries, a.ratioThreshold(), a.pointThreshold()),
            new DrilldownTool(queries),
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
  QuestionParser questionParser(
      PlatformProperties props,
      ObjectProvider<ChatClient.Builder> chat,
      QueryService queries,
      ModelCatalog models,
      io.staffos.app.intelligence.Discovery discovery) {
    return new RoutedParser(models, queries, deploymentParser(props, chat, queries), discovery);
  }

  private static QuestionParser deploymentParser(
      PlatformProperties props, ObjectProvider<ChatClient.Builder> chat, QueryService queries) {
    RuleBasedQuestionParser rules = new RuleBasedQuestionParser(queries::today);
    var llm = props.llm();
    if (llm != null && llm.enabled() && !llm.baseUrl().isBlank()) {
      return new LlmQuestionParser(
          new CompatibleLlmClient(llm.baseUrl(), llm.model(), llm.apiKey(), llm.timeoutSeconds()),
          queries,
          rules);
    }
    ChatClient.Builder builder = chat.getIfAvailable();
    if (props.llm() != null && props.llm().enabled() && builder != null) {
      return new LlmQuestionParser(new SpringAiLlmClient(builder.build()), queries, rules);
    }
    if (llm != null && llm.enabled()) {
      throw new IllegalArgumentException("启用模型需要配置 BI_LLM_BASE_URL 和 BI_LLM_MODEL 或提供 ChatClient");
    }
    return rules;
  }

  @Bean
  PlanExecutor planExecutor(ToolBox tools, ExecutorService agentExecutor, ResourceLimits limits) {
    return new PlanExecutor(
        tools, agentExecutor, limits.maxQueryTimeout().plus(Duration.ofSeconds(30)));
  }

  @Bean
  AgentService agentService(
      SemanticRepository semantics,
      QueryService queries,
      QuestionParser parser,
      SkillRegistry skills,
      PlanExecutor planExecutor,
      SessionEventStore events,
      SessionStore sessions,
      Clock clock) {
    return new AgentService(
        semantics,
        queries,
        parser,
        skills,
        planExecutor,
        new ReviewAgent(),
        events,
        sessions,
        clock);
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
      ProposalStore store,
      SemanticCheck check,
      MetricService metrics,
      MetricChangeStore changes,
      Clock clock) {
    return new EvolutionService(
        semantics, store, check, new MetricCaliberProposals(semantics, metrics, changes), clock);
  }

  @Bean
  ProposalMiner proposalMiner(
      SemanticRepository semantics,
      WordChoices choices,
      EvolutionService evolution,
      QueryService queries,
      Clock clock) {
    return new ProposalMiner(semantics, choices, evolution, queries, clock);
  }

  @Bean
  FeedbackSignals feedbackSignals(
      EvolutionService evolution,
      AnswerFeedbackStore feedback,
      SemanticRepository semantics,
      Clock clock) {
    return new FeedbackSignals(evolution, feedback, semantics, clock);
  }

  @Bean
  UsageRuleService usageRuleService(SemanticRepository semantics) {
    return new UsageRuleService(semantics);
  }

  @Bean
  SemanticCheck semanticCheck(
      QueryService queries,
      AnswerFeedbackStore feedback,
      SessionEventStore events,
      AskedQuestions asked,
      Clock clock) {
    return new SemanticCheck(queries, feedback, events, asked, clock);
  }
}
