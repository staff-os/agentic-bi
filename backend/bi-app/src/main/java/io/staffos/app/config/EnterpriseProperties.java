package io.staffos.app.config;

import io.staffos.datasource.DataSourceType;
import io.staffos.monitor.Channel;
import java.net.URI;
import java.time.Duration;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 外部快照来源和企业消息设置，由部署人员维护。
 *
 * @param sources 外部快照来源
 * @param routes 按租户、用户和渠道绑定的机器人地址
 * @param publicUrl 用户在浏览器中打开智析 BI 的完整地址，用于消息中的站内链接。未填写时不能推送周报
 */
@ConfigurationProperties("bi.enterprise")
public record EnterpriseProperties(
    List<Source> sources, List<Route> routes, @Nullable String publicUrl) {
  public EnterpriseProperties {
    sources = sources == null ? List.of() : List.copyOf(sources);
    routes = routes == null ? List.of() : List.copyOf(routes);
    publicUrl = publicUrl == null || publicUrl.isBlank() ? null : publicUrl.strip();
    if (publicUrl != null && !linkable(publicUrl)) {
      throw new IllegalArgumentException("public-url 需为 http 或 https 地址，且不含账号、参数和锚点");
    }
  }

  private static boolean linkable(String url) {
    URI uri = URI.create(url);
    return url.length() <= 300
        && ("https".equals(uri.getScheme()) || "http".equals(uri.getScheme()))
        && uri.getHost() != null
        && uri.getUserInfo() == null
        && uri.getQuery() == null
        && uri.getFragment() == null;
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
