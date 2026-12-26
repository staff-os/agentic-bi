package io.staffos.app.config;

import io.staffos.dashboard.DashboardCodec;
import io.staffos.dashboard.DashboardService;
import io.staffos.dashboard.DashboardStore;
import io.staffos.query.QueryService;
import io.staffos.query.acl.ExportGuard;
import io.staffos.semantic.service.SemanticRepository;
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
            DashboardStore store,
            SemanticRepository semantics,
            QueryService queries,
            ExportGuard exports,
            Clock clock,
            org.springframework.beans.factory.ObjectProvider<
                            io.staffos.app.intelligence.GoalReferences>
                    goals) {
        var service = new DashboardService(store, semantics, queries, exports, clock);
        service.goalAccess((s, id) -> goals.getObject().check(s, id));
        return service;
    }
}
