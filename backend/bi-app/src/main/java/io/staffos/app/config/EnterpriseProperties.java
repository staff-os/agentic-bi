package io.staffos.app.config;

import io.staffos.datasource.DataSourceType;
import io.staffos.monitor.Channel;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("bi.enterprise")
public record EnterpriseProperties(List<Source> sources, List<Route> routes) {
  public EnterpriseProperties {
    sources = sources == null ? List.of() : List.copyOf(sources);
    routes = routes == null ? List.of() : List.copyOf(routes);
  }

  public record Source(
      String tenant,
      String key,
      String name,
      DataSourceType type,
      String url,
      String username,
      String password,
      String query) {
    @Override
    public String toString() {
      return "Source[" + key + "]";
    }
  }

  public record Route(
      String tenant, String recipient, Channel channel, String url, boolean includeDetails) {
    @Override
    public String toString() {
      return "Route[" + channel + "]";
    }
  }
}
