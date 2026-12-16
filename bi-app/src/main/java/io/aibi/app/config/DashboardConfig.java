package io.aibi.app.config;

import io.aibi.dashboard.DashboardCodec;
import io.aibi.dashboard.DashboardService;
import io.aibi.dashboard.DashboardStore;
import io.aibi.query.QueryService;
import io.aibi.semantic.service.SemanticRepository;
import java.time.Clock;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Dashboards: stored in the database, queried per viewer through the query engine. */
@Configuration(proxyBeanMethods = false)
public class DashboardConfig {

  @Bean
  DashboardCodec dashboardCodec(QueryService queries) {
    return new DashboardCodec(queries.parser());
  }

  @Bean
  DashboardService dashboardService(
      DashboardStore store, SemanticRepository semantics, QueryService queries, Clock clock) {
    return new DashboardService(store, semantics, queries, clock);
  }
}
