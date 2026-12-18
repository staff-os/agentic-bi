package io.aibi.app.config;

import io.aibi.datasource.DataSourceService;
import io.aibi.freshness.FreshnessNotifier;
import io.aibi.freshness.FreshnessService;
import io.aibi.freshness.FreshnessStore;
import io.aibi.freshness.SyncService;
import io.aibi.modeling.DatasetStore;
import io.aibi.monitor.InboxStore;
import io.aibi.monitor.MonitorService;
import io.aibi.query.exec.QueryExecutor;
import io.aibi.semantic.service.SemanticRepository;
import java.time.Clock;
import java.time.Duration;
import java.time.ZoneId;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Data freshness: probes of each published dataset's latest date, data versions for the result
 * cache, readiness of scheduled sends, and daily metadata sync of data sources.
 */
@Configuration(proxyBeanMethods = false)
public class FreshnessConfig {

  /** Probes go to the warehouse directly, not through the query service that reads them. */
  @Bean
  FreshnessService freshnessService(
      SemanticRepository semantics,
      QueryExecutor executor,
      FreshnessStore store,
      Clock clock,
      ZoneId zone,
      @Value("${bi.platform.freshness.interval:PT10M}") Duration interval) {
    return new FreshnessService(semantics, executor, store, clock, zone, interval);
  }

  @Bean
  FreshnessNotifier freshnessNotifier(
      InboxStore inbox, DataSourceService sources, DatasetStore datasets, Clock clock) {
    return new InboxFreshnessNotifier(inbox, sources, datasets, clock);
  }

  @Bean
  SyncService syncService(
      DataSourceService sources,
      SemanticRepository semantics,
      FreshnessStore store,
      FreshnessNotifier notifier,
      Clock clock,
      ZoneId zone) {
    return new SyncService(sources, semantics, store, notifier, clock, zone);
  }

  /** Subscriptions and alerts wait for the datasets behind their metrics. */
  @Bean
  SmartInitializingSingleton monitorReadiness(
      MonitorService monitors, FreshnessService freshness, SemanticRepository semantics) {
    return () -> monitors.useReadiness(new MetricReadiness(freshness, semantics));
  }
}
