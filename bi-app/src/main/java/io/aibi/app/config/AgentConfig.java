package io.aibi.app.config;

import io.aibi.agent.AgentService;
import io.aibi.agent.QuestionService;
import io.aibi.agent.SessionStore;
import io.aibi.agent.event.SessionEventStore;
import io.aibi.agent.memory.AnswerFeedbackStore;
import io.aibi.agent.memory.SavedQuestionStore;
import io.aibi.agent.nlq.LlmQuestionParser;
import io.aibi.agent.nlq.QuestionParser;
import io.aibi.agent.nlq.RuleBasedQuestionParser;
import io.aibi.agent.nlq.SpringAiLlmClient;
import io.aibi.agent.plan.PlanExecutor;
import io.aibi.agent.tool.DrilldownTool;
import io.aibi.agent.tool.EventRecallTool;
import io.aibi.agent.tool.MetricChangeTool;
import io.aibi.agent.tool.SemanticQueryTool;
import io.aibi.agent.tool.SqlExploreTool;
import io.aibi.agent.tool.ToolBox;
import io.aibi.agent.tool.WriteReportTool;
import io.aibi.evolution.EvolutionService;
import io.aibi.governance.limits.ResourceLimits;
import io.aibi.query.QueryService;
import io.aibi.query.gateway.SqlGateway;
import io.aibi.query.time.TimeResolver;
import io.aibi.review.ReviewAgent;
import io.aibi.semantic.service.CaliberGovernance;
import io.aibi.semantic.service.DependentAssetProvider;
import io.aibi.semantic.service.SemanticRepository;
import io.aibi.skill.BuiltinTools;
import io.aibi.skill.SkillRegistry;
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
      PlatformProperties props) {
    PlatformProperties.Analysis a =
        props.analysis() == null ? new PlatformProperties.Analysis(0.03, 0.002) : props.analysis();
    return new ToolBox(
        tools,
        List.of(
            new SemanticQueryTool(queries),
            new MetricChangeTool(queries, a.ratioThreshold(), a.pointThreshold()),
            new DrilldownTool(queries),
            new EventRecallTool(semantics, time),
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
      PlatformProperties props, ObjectProvider<ChatClient.Builder> chat, QueryService queries) {
    RuleBasedQuestionParser rules = new RuleBasedQuestionParser();
    ChatClient.Builder builder = chat.getIfAvailable();
    if (props.llm() != null && props.llm().enabled() && builder != null) {
      return new LlmQuestionParser(new SpringAiLlmClient(builder.build()), queries, rules);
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
  CaliberGovernance caliberGovernance(
      SemanticRepository semantics, List<DependentAssetProvider> assets) {
    // Dashboards (and later subscriptions) register here so metric impact lists them.
    return new CaliberGovernance(semantics, assets);
  }

  @Bean
  EvolutionService evolutionService(
      SemanticRepository semantics,
      CaliberGovernance governance,
      QueryService queries,
      Clock clock) {
    return new EvolutionService(semantics, governance, queries, clock);
  }
}
