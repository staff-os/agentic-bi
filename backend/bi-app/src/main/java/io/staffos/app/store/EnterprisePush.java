package io.staffos.app.store;

import io.staffos.app.config.EnterpriseProperties;
import io.staffos.monitor.Channel;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Optional;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/** 仅在投递时按租户、用户和渠道取出机器人地址，不写入消息、日志或历史记录。 */
@Component
public class EnterprisePush {
  private final EnterpriseProperties settings;
  private final JsonMapper json;

  public EnterprisePush(EnterpriseProperties settings, JsonMapper json) {
    this.settings = settings;
    this.json = json;
  }

  Optional<EnterpriseProperties.Route> route(String tenant, String user, Channel channel) {
    var matches =
        settings.routes().stream()
            .filter(r ->
                tenant.equals(r.tenant()) && user.equals(r.recipient()) && r.channel() == channel)
            .toList();
    if (matches.size() != 1) {
      return Optional.empty();
    }
    return Optional.of(matches.getFirst()).filter(r -> r.url() != null && !r.url().isBlank());
  }

  void send(String tenant, String user, Channel c, String title, String body, long id)
      throws IOException {
    var target = route(tenant, user, c).orElseThrow(() -> new IOException("渠道未配置"));
    if (!target.includeDetails()) {
      title = "智析 BI 通知";
      body = "有新的订阅或告警，请登录智析 BI 查看。";
    }
    String message = title + "\n" + body;
    if (message.getBytes(StandardCharsets.UTF_8).length > 2000) {
      int end =
          message.offsetByCodePoints(0, Math.min(480, message.codePointCount(0, message.length())));
      message = message.substring(0, end) + "… 请登录智析 BI 查看";
    }
    var text = Map.of("content", message);
    Object payload =
        switch (c) {
          case WECOM, DINGTALK -> Map.of("msgtype", "text", "text", text);
          case FEISHU -> Map.of("msg_type", "text", "content", Map.of("text", message));
          case WEBHOOK ->
              target.includeDetails()
                  ? Map.of("id", id, "title", title, "body", body, "recipient", user)
                  : Map.of("id", id, "title", title, "body", body);
          default -> throw new IOException("不支持的渠道");
        };
    byte[] response =
        EnterpriseHttp.request(
            target.url(),
            Map.of("Content-Type", "application/json; charset=utf-8"),
            json.writeValueAsBytes(payload),
            65536);
    if (c != Channel.WEBHOOK) {
      var result = json.readTree(response);
      var code = result.path(c == Channel.FEISHU ? "code" : "errcode");
      if (!code.isIntegralNumber() || code.asLong() != 0) {
        throw new IOException("机器人未确认接收");
      }
    }
  }
}
