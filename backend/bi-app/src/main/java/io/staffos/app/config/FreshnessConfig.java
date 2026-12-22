package io.staffos.app.config;

import io.staffos.datasource.DataSourceService;
import io.staffos.freshness.FreshnessNotifier;
import io.staffos.freshness.FreshnessService;
import io.staffos.freshness.FreshnessStore;
import io.staffos.freshness.JoinKeys;
import io.staffos.freshness.SyncService;
import io.staffos.modeling.DatasetStore;
import io.staffos.monitor.InboxStore;
import io.staffos.monitor.MonitorService;
import io.staffos.query.exec.QueryExecutor;
import io.staffos.semantic.service.SemanticRepository;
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
  JoinKeys joinKeys(
      SemanticRepository semantics,
      QueryExecutor executor,
      FreshnessStore store,
      FreshnessNotifier notifier,
      Clock clock) {
    return new JoinKeys(semantics, executor, store, notifier, clock);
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
