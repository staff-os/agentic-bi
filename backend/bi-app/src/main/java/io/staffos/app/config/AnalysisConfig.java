package io.staffos.app.config;

import io.staffos.analysis.AnalysisService;
import io.staffos.analysis.AnalysisStore;
import io.staffos.query.QueryService;
import io.staffos.semantic.service.SemanticRepository;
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
