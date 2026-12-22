package io.staffos.app.config;

import io.staffos.datasource.DataSourceType;
import io.staffos.monitor.Channel;
import java.time.Duration;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("bi.enterprise")
public record EnterpriseProperties(List<Source> sources, List<Route> routes) {
  public EnterpriseProperties {
    sources = sources == null ? List.of() : List.copyOf(sources);
    routes = routes == null ? List.of() : List.copyOf(routes);
  }

  /**
   * 一个外部快照来源。
   *
   * @param refresh 定时刷新周期，例如 PT1H。留空或为 0 时只能手动刷新
   */
  public record Source(
      String tenant,
      String key,
      String name,
      DataSourceType type,
      String url,
      String username,
      String password,
      String query,
      @Nullable Duration refresh) {
    public Source {
      if (refresh != null && refresh.isNegative()) {
        throw new IllegalArgumentException("快照刷新周期不能为负数");
      }
    }

    public boolean scheduled() {
      return refresh != null && !refresh.isZero();
    }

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
