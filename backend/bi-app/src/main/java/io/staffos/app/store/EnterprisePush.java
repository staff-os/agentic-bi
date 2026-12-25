package io.staffos.app.store;

import io.staffos.app.config.EnterpriseProperties;
import io.staffos.monitor.Channel;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import org.jspecify.annotations.Nullable;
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
                                tenant.equals(r.tenant())
                                        && user.equals(r.recipient())
                                        && r.channel() == channel)
                        .toList();
        if (matches.size() != 1) {
            return Optional.empty();
        }
        return Optional.of(matches.getFirst()).filter(r -> r.url() != null && !r.url().isBlank());
    }

    /** 机器人是否还绑定了其他用户。发到这里的消息，绑定同一机器人的人都能看到。 */
    boolean shared(String tenant, String user, Channel channel) {
        String url = route(tenant, user, channel).orElseThrow().url();
        return settings.routes().stream()
                .anyMatch(r ->
                        url.equals(r.url())
                                && !(tenant.equals(r.tenant()) && user.equals(r.recipient())));
    }

    /** 打开周报全文的站内链接。未配置访问地址时为空。 */
    Optional<String> reportLink(String report) {
        String base = settings.publicUrl();
        return base == null
                ? Optional.empty()
                : Optional.of(base + (base.endsWith("/") ? "" : "/") + "?report=" + report);
    }

    /** 部署方是否配置了站内链接的访问地址。 */
    boolean linksReady() {
        return settings.publicUrl() != null;
    }

    /**
     * 发送一条消息。
     *
     * @param report 周报标识，消息末尾附全文链接。看板订阅和告警为空
     */
    void send(
            String tenant,
            String user,
            Channel c,
            String title,
            String body,
            long id,
            @Nullable String report)
            throws IOException {
        var target = route(tenant, user, c).orElseThrow(() -> new IOException("渠道未配置"));
        String link =
                report == null
                        ? null
                        : reportLink(report).orElseThrow(() -> new IOException("未配置站内链接的访问地址"));
        if (!target.includeDetails()) {
            title = "智析 BI 通知";
            body = link == null ? "有新的订阅或告警，请登录智析 BI 查看。" : "有新的经营报告，请登录智析 BI 查看。";
        }
        String tail = link == null ? "" : "\n查看完整报告：" + link;
        String message = shorten(title + "\n" + body, 2000 - bytes(tail)) + tail;
        var text = Map.of("content", message);
        Object payload =
                switch (c) {
                    case WECOM, DINGTALK -> Map.of("msgtype", "text", "text", text);
                    case FEISHU -> Map.of("msg_type", "text", "content", Map.of("text", message));
                    case WEBHOOK -> webhook(target, title, body, id, link);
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

    private static Map<String, Object> webhook(
            EnterpriseProperties.Route target,
            String title,
            String body,
            long id,
            @Nullable String link) {
        var out = new LinkedHashMap<String, Object>();
        out.put("id", id);
        out.put("title", title);
        out.put("body", body);
        if (link != null) {
            out.put("link", link);
        }
        if (target.includeDetails()) {
            out.put("recipient", target.recipient());
        }
        return out;
    }

    private static int bytes(String text) {
        return text.getBytes(StandardCharsets.UTF_8).length;
    }

    /** 机器人限制单条消息的字节数，截断时保留完整字符并给链接留出空间。 */
    private static String shorten(String text, int room) {
        if (bytes(text) <= room) {
            return text;
        }
        int keep = Math.min(Math.min(480, (room - 40) / 4), text.codePointCount(0, text.length()));
        return text.substring(0, text.offsetByCodePoints(0, keep)) + "… 请登录智析 BI 查看";
    }
}
