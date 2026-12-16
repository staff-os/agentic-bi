package io.aibi.app.config;

import io.aibi.common.ScopeResolver;
import io.aibi.common.directory.UserDirectory;
import io.aibi.dashboard.DashboardCodec;
import io.aibi.dashboard.DashboardService;
import io.aibi.monitor.InboxService;
import io.aibi.monitor.InboxStore;
import io.aibi.monitor.MailOutbox;
import io.aibi.monitor.MonitorCodec;
import io.aibi.monitor.MonitorService;
import io.aibi.monitor.MonitorStore;
import io.aibi.query.QueryService;
import io.aibi.semantic.service.SemanticRepository;
import java.time.Clock;
import java.time.ZoneId;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Subscriptions, alerts and the inbox. Every scheduled run computes each recipient's numbers with
 * that recipient's own permissions, as recorded in the user directory.
 */
@Configuration(proxyBeanMethods = false)
public class MonitorConfig {

  @Bean
  MonitorCodec monitorCodec(DashboardCodec dashboards) {
    return new MonitorCodec(dashboards);
  }

  @Bean
  ResolvedUserDirectory.Holder resolvedUserDirectory(
      UserDirectory directory, ScopeResolver grants) {
    return new ResolvedUserDirectory.Holder(new ResolvedUserDirectory(directory, grants));
  }

  @Bean
  MonitorService monitorService(
      MonitorStore store,
      InboxStore inbox,
      ResolvedUserDirectory.Holder directory,
      MailOutbox mail,
      DashboardService dashboards,
      QueryService queries,
      SemanticRepository semantics,
      Clock clock,
      ZoneId zone) {
    return new MonitorService(
        store, inbox, directory.directory(), mail, dashboards, queries, semantics, clock, zone);
  }

  @Bean
  InboxService inboxService(InboxStore inbox, Clock clock) {
    return new InboxService(inbox, clock);
  }
}
