package io.staffos.app.config;

import io.micrometer.core.instrument.MeterRegistry;
import io.staffos.datasource.DataSourceService;
import io.staffos.modeling.DatabasePlanner;
import io.staffos.modeling.DatasetStore;
import io.staffos.modeling.ModelingService;
import io.staffos.modeling.SemanticInference;
import io.staffos.query.QueryService;
import io.staffos.query.acl.PermissionEngine;
import io.staffos.semantic.service.SemanticRepository;
import java.time.Clock;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.event.EventListener;
import org.springframework.core.annotation.Order;

/** Dataset modeling: drafts in the database, published versions applied to the semantic layer. */
@Configuration(proxyBeanMethods = false)
public class ModelingConfig {

    @Bean
    DatabasePlanner databasePlanner(
            ModelingService modeling,
            DataSourceService sources,
            SemanticRepository semantics,
            SemanticInference inference) {
        return new DatabasePlanner(modeling, sources, semantics, inference);
    }

    @Bean
    SemanticInference semanticInference(
            @Value("${BI_MODELING_INFERENCE:OFF}") SemanticInference.Mode mode,
            ModelCatalog models,
            MeterRegistry registry) {
        return new SemanticInference(
                mode,
                models::modeling,
                stats -> {
                    var outcome =
                            stats.failed() ? "failed" : stats.accepted() > 0 ? "proposed" : "empty";
                    registry.counter(
                                    "bi.modeling.inference",
                                    "mode",
                                    mode.name(),
                                    "outcome",
                                    outcome)
                            .increment();
                    registry.counter(
                                    "bi.modeling.inference.terms",
                                    "mode",
                                    mode.name(),
                                    "stage",
                                    "proposed")
                            .increment(stats.proposed());
                    registry.counter(
                                    "bi.modeling.inference.terms",
                                    "mode",
                                    mode.name(),
                                    "stage",
                                    "verified")
                            .increment(stats.verified());
                    registry.counter(
                                    "bi.modeling.inference.terms",
                                    "mode",
                                    mode.name(),
                                    "stage",
                                    "accepted")
                            .increment(stats.accepted());
                });
    }

    @Bean
    ModelingService modelingService(
            DatasetStore store,
            DataSourceService dataSources,
            SemanticRepository semantics,
            QueryService queries,
            PermissionEngine permissions,
            Clock clock) {
        return new ModelingService(store, dataSources, semantics, queries, permissions, clock);
    }

    /** After built-in sources are synced, published datasets join the YAML model. */
    @EventListener(ApplicationReadyEvent.class)
    @Order(10)
    void loadPublished(ApplicationReadyEvent event) {
        event.getApplicationContext().getBean(ModelingService.class).loadPublished();
    }
}
