package io.staffos.app.config;

import io.staffos.datasource.DataSourceService;
import io.staffos.modeling.DatasetStore;
import io.staffos.modeling.ModelingService;
import io.staffos.query.QueryService;
import io.staffos.query.acl.PermissionEngine;
import io.staffos.semantic.service.SemanticRepository;
import java.time.Clock;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.event.EventListener;
import org.springframework.core.annotation.Order;

/** Dataset modeling: drafts in the database, published versions applied to the semantic layer. */
@Configuration(proxyBeanMethods = false)
public class ModelingConfig {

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
