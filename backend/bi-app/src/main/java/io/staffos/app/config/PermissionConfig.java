package io.staffos.app.config;

import io.staffos.common.directory.UserDirectory;
import io.staffos.modeling.ModelingService;
import io.staffos.permission.PermissionDirectory;
import io.staffos.permission.PermissionPreview;
import io.staffos.permission.PermissionService;
import io.staffos.permission.PermissionStore;
import io.staffos.query.QueryService;
import io.staffos.query.acl.PermissionEngine;
import io.staffos.semantic.service.SemanticRepository;
import java.time.Clock;
import java.time.Duration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Data permissions. The directory is the platform's {@link io.staffos.common.ScopeResolver} (every
 * request's scope gets the grants added) and the permission engine's source of dataset policies.
 */
@Configuration(proxyBeanMethods = false)
public class PermissionConfig {

    @Bean
    PermissionDirectory permissionDirectory(
            PermissionStore store,
            Clock clock,
            @Value("${bi.platform.permission-recheck:PT5S}") Duration recheck) {
        return new PermissionDirectory(store, clock, recheck);
    }

    @Bean
    PermissionService permissionService(
            PermissionStore store,
            PermissionDirectory directory,
            SemanticRepository semantics,
            UserDirectory users,
            Clock clock) {
        return new PermissionService(store, directory, semantics, users, clock);
    }

    @Bean
    PermissionPreview permissionPreview(
            PermissionService service,
            PermissionDirectory directory,
            PermissionEngine engine,
            SemanticRepository semantics,
            QueryService queries,
            ModelingService modeling) {
        return new PermissionPreview(service, directory, engine, semantics, queries, modeling);
    }
}
