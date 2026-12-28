package io.staffos.app.config;

import io.staffos.metrics.MetricChangeStore;
import io.staffos.metrics.MetricNotifier;
import io.staffos.metrics.MetricService;
import io.staffos.monitor.InboxStore;
import io.staffos.query.QueryService;
import io.staffos.semantic.service.DependentAssetProvider;
import io.staffos.semantic.service.SemanticRepository;
import java.time.Clock;
import java.util.List;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.event.EventListener;
import org.springframework.core.annotation.Order;

/** Metric management: caliber changes and composite metrics kept in the database. */
@Configuration(proxyBeanMethods = false)
public class MetricsConfig {

    @Bean
    MetricNotifier metricNotifier(InboxStore inbox, Clock clock) {
        return new InboxMetricNotifier(inbox, clock);
    }

    @Bean
    MetricService metricService(
            SemanticRepository semantics,
            QueryService queries,
            MetricChangeStore store,
            MetricNotifier notifier,
            List<DependentAssetProvider> assets,
            Clock clock,
            io.staffos.app.diagnostics.HealthObservations observations) {
        return new MetricService(
                semantics, queries, store, notifier, assets, clock, observations::switched);
    }

    /** After published datasets are back, approved calibers and composite metrics follow. */
    @EventListener(ApplicationReadyEvent.class)
    @Order(20)
    void restoreMetrics(ApplicationReadyEvent event) {
        event.getApplicationContext().getBean(MetricService.class).restore();
    }
}
