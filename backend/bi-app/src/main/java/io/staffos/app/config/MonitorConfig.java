package io.staffos.app.config;

import io.staffos.common.ScopeResolver;
import io.staffos.common.directory.UserDirectory;
import io.staffos.dashboard.DashboardCodec;
import io.staffos.dashboard.DashboardService;
import io.staffos.monitor.InboxService;
import io.staffos.monitor.InboxStore;
import io.staffos.monitor.MailOutbox;
import io.staffos.monitor.MonitorCodec;
import io.staffos.monitor.MonitorService;
import io.staffos.monitor.MonitorStore;
import io.staffos.query.QueryService;
import io.staffos.semantic.service.SemanticRepository;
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
