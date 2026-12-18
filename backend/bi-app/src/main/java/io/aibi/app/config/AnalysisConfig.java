package io.aibi.app.config;

import io.aibi.analysis.AnalysisService;
import io.aibi.analysis.AnalysisStore;
import io.aibi.query.QueryService;
import io.aibi.semantic.service.SemanticRepository;
import java.time.Clock;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Self-service analysis: running layouts and keeping saved analyses. */
@Configuration(proxyBeanMethods = false)
public class AnalysisConfig {

  @Bean
  AnalysisService analysisService(
      SemanticRepository semantics, QueryService queries, AnalysisStore store, Clock clock) {
    return new AnalysisService(semantics, queries, store, clock);
  }
}
