package io.staffos.app.store;

import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.common.directory.UserDirectory;
import io.staffos.monitor.Channel;
import java.time.Clock;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;

/** 周报的投递渠道和接收人。企业消息沿用看板订阅的用户目录和渠道绑定。 */
@Component
public class ReportRecipients {
  private static final int MAX_MEMBERS = 50;

  private final UserDirectory directory;
  private final EnterprisePush push;
  private final Clock clock;

  public ReportRecipients(UserDirectory directory, EnterprisePush push, Clock clock) {
    this.directory = directory;
    this.push = push;
    this.clock = clock;
  }

  /**
   * 核对后的投递目标。未选择的渠道不保留接收人。
   *
   * @param channels 投递渠道，去重后按固定顺序排列
   * @param emails 收件邮箱
   * @param members 企业消息接收人
   */
  public record Targets(List<Channel> channels, List<String> emails, List<String> members) {}

  /** 是否具备推送周报的条件。消息必须带站内链接，因此需要先配置访问地址。 */
  public boolean pushReady() {
    return push.linksReady();
  }

  /** 核对新建周报的渠道和接收人。未传渠道时按邮件处理，与原有接口一致。 */
  public Targets check(
      String tenant,
      @Nullable List<String> channels,
      @Nullable List<String> emails,
      @Nullable List<String> members) {
    List<Channel> selected = channels == null ? List.of(Channel.EMAIL) : parse(channels);
    if (selected.isEmpty()) {
      throw invalid("请至少选择一个投递渠道");
    }
    List<String> addresses = List.of();
    if (selected.contains(Channel.EMAIL)) {
      MailQueue.validate(emails);
      addresses = List.copyOf(emails == null ? List.of() : emails);
    }
    if (selected.stream().noneMatch(Channel::external)) {
      return new Targets(selected, addresses, List.of());
    }
    if (!pushReady()) {
      throw invalid("管理员尚未配置站内链接的访问地址，暂不能推送周报");
    }
    Set<String> users = new LinkedHashSet<>(members == null ? List.of() : members);
    if (users.isEmpty() || users.size() > MAX_MEMBERS) {
      throw invalid("请选择 1–" + MAX_MEMBERS + " 位企业消息接收人");
    }
    List<String> problems = new ArrayList<>();
    for (Channel c : selected) {
      for (String user : users) {
        String why = c.external() ? problem(tenant, user, c) : null;
        if (why != null) {
          problems.add(user + " " + why);
        }
      }
    }
    if (!problems.isEmpty()) {
      throw invalid("无法推送：" + String.join("、", new LinkedHashSet<>(problems)));
    }
    return new Targets(selected, addresses, List.copyOf(users));
  }

  /** 接收人当前不能通过该渠道收到消息的原因，可以投递时为空。 */
  @Nullable String problem(String tenant, String user, Channel channel) {
    var profile = directory.find(tenant, user);
    if (profile.isEmpty()) {
      return "不在用户目录中";
    }
    if (profile.get().stale(clock.instant())) {
      return "超过 30 天未登录";
    }
    return push.route(tenant, user, channel).isEmpty() ? "未绑定" + channel.label() : null;
  }

  /** 机器人地址，只用于在同一次运行内合并重复消息，不得记录或返回给用户。 */
  String robot(String tenant, String user, Channel channel) {
    return push.route(tenant, user, channel).orElseThrow().url();
  }

  private static List<Channel> parse(List<String> names) {
    Set<Channel> out = new LinkedHashSet<>();
    for (String name : names) {
      Channel c = null;
      for (Channel x : Channel.values()) {
        if (x != Channel.INBOX && x.name().toLowerCase(Locale.ROOT).equals(name)) {
          c = x;
        }
      }
      if (c == null) {
        throw invalid("周报不支持所选的投递渠道");
      }
      out.add(c);
    }
    return out.stream().sorted().toList();
  }

  private static BiException invalid(String message) {
    return new BiException(ErrorCode.INVALID_REQUEST, message);
  }
}
