package io.aibi.governance;

import io.aibi.common.BiException;
import io.aibi.common.ErrorCode;
import io.aibi.common.Scope;
import io.aibi.governance.audit.AuditRecord;
import io.aibi.governance.audit.AuditSink;
import io.aibi.governance.audit.Audited;
import io.aibi.governance.security.CurrentScope;
import java.time.Clock;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

/** Minimal app to exercise the governance layer through HTTP in isolation. */
@Configuration
@Profile("governance-test")
@EnableAutoConfiguration
@ComponentScan(basePackages = "io.aibi.governance")
public class GovernanceTestApp {
  static final List<AuditRecord> AUDIT = new CopyOnWriteArrayList<>();

  @Bean
  Clock clock() {
    return Clock.systemUTC();
  }

  @Bean
  AuditSink auditSink() {
    return AUDIT::add;
  }

  @RestController
  @Profile("governance-test")
  static class Probe {
    @Audited("probe.echo")
    @GetMapping("/api/v1/probe/{name}")
    public Scope echo(@PathVariable String name) {
      if ("missing".equals(name)) {
        throw new BiException(ErrorCode.NOT_FOUND, "nothing called " + name);
      }
      return CurrentScope.get();
    }
  }
}
