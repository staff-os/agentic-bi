package io.staffos.app.config;

import io.staffos.datasource.DataSourceType;
import io.staffos.monitor.Channel;
import java.net.URI;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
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
   * @param paging 接口的分页方式，仅用于 API。留空时只取一次响应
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
      @Nullable Duration refresh,
      @Nullable Paging paging) {
    public Source {
      if (paging != null && type != DataSourceType.API) {
        throw new IllegalArgumentException("只有 API 类型的快照可以设置分页");
      }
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

  public enum PageMode {
    PAGE,
    CURSOR
  }

  /**
   * 外部接口的分页方式。
   *
   * @param mode 按页码或游标翻页
   * @param param 页码或游标的参数名，默认 page 和 cursor
   * @param start 第一页的页码，默认 1
   * @param sizeParam 每页条数的参数名，留空时不发送
   * @param size 每页条数
   * @param next 响应中下一页游标的位置，例如 paging.next
   * @param total 响应中总条数的位置，例如 paging.total。留空时读到空页为止
   */
  public record Paging(
      PageMode mode,
      @Nullable String param,
      @Nullable Integer start,
      @Nullable String sizeParam,
      @Nullable Integer size,
      @Nullable String next,
      @Nullable String total) {
    public Paging {
      if (mode == null) {
        throw new IllegalArgumentException("请设置分页方式 PAGE 或 CURSOR");
      }
      if (mode == PageMode.CURSOR && (next == null || next.isBlank())) {
        throw new IllegalArgumentException("游标分页需要设置 next");
      }
      if ((sizeParam == null) != (size == null) || size != null && size < 1) {
        throw new IllegalArgumentException("size-param 与 size 需同时设置，且 size 大于 0");
      }
      param = param == null || param.isBlank() ? mode.name().toLowerCase(Locale.ROOT) : param;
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
