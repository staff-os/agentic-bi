package io.staffos.app.store;

import io.staffos.common.BiException;
import io.staffos.common.Copies;
import io.staffos.common.ErrorCode;
import io.staffos.common.Scope;
import io.staffos.common.directory.UserDirectory;
import io.staffos.common.directory.UserProfile;
import io.staffos.monitor.Channel;
import io.staffos.scheduler.ReportSchedule;
import io.staffos.scheduler.ReportSchedule.Basis;
import io.staffos.scheduler.ReportSkipped;
import java.time.Clock;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * 周报的投递渠道和接收人。企业消息沿用看板订阅的用户目录和渠道绑定。
 *
 * <p>按收件人权限生成时，接收人必须是用户目录中的账号。按创建者权限生成时可以填写没有账号的邮箱，但域名须在部署配置的范围内，并由管理员批准。
 */
@Component
public class ReportRecipients {
    private static final int MAX_MEMBERS = 50;

    private final UserDirectory directory;
    private final EnterprisePush push;
    private final Clock clock;
    private final Set<String> domains;

    public ReportRecipients(
            UserDirectory directory,
            EnterprisePush push,
            Clock clock,
            @Value("${bi.reports.mail-domains:}") List<String> domains) {
        this.domains =
                domains.stream()
                        .map(d -> d.strip().toLowerCase(Locale.ROOT))
                        .filter(d -> !d.isEmpty())
                        .collect(Collectors.toUnmodifiableSet());
        this.directory = directory;
        this.push = push;
        this.clock = clock;
    }

    /**
     * 核对后的投递目标。未选择的渠道不保留接收人。
     *
     * @param channels 投递渠道，去重后按固定顺序排列
     * @param emails 收件邮箱，只用于按创建者权限生成
     * @param members 接收人账号
     * @param external 没有账号的收件邮箱，须由管理员批准
     */
    public record Targets(
            List<Channel> channels,
            List<String> emails,
            List<String> members,
            List<String> external) {}

    /** 是否具备推送周报的条件。消息必须带站内链接，因此需要先配置访问地址。 */
    public boolean pushReady() {
        return push.linksReady();
    }

    /** 核对周报的渠道和接收人。未传渠道时按邮件处理，与原有接口一致。 */
    public Targets check(
            String tenant,
            Basis basis,
            @Nullable List<String> channels,
            @Nullable List<String> emails,
            @Nullable List<String> members) {
        List<Channel> selected = channels == null ? List.of(Channel.EMAIL) : parse(channels);
        if (selected.isEmpty()) {
            throw invalid("请至少选择一个投递渠道");
        }
        if (basis == Basis.RECIPIENT) {
            Set<String> users = new LinkedHashSet<>(Copies.list(members));
            if (selected.contains(Channel.EMAIL)) {
                users.addAll(accounts(tenant, Copies.list(emails)));
            }
            return new Targets(selected, List.of(), usable(tenant, selected, users), List.of());
        }
        List<String> addresses = List.of();
        if (selected.contains(Channel.EMAIL)) {
            MailQueue.validate(emails);
            addresses = Copies.list(emails);
        }
        List<String> external = external(tenant, addresses);
        List<Channel> push = selected.stream().filter(Channel::external).toList();
        if (push.isEmpty()) {
            return new Targets(selected, addresses, List.of(), external);
        }
        List<String> users = usable(tenant, push, new LinkedHashSet<>(Copies.list(members)));
        return new Targets(selected, addresses, users, external);
    }

    /** 每位接收人都须能通过所选的全部渠道收到消息。 */
    private List<String> usable(String tenant, List<Channel> selected, Set<String> users) {
        boolean external = selected.stream().anyMatch(Channel::external);
        if (external && !pushReady()) {
            throw invalid("管理员尚未配置站内链接的访问地址，暂不能推送报告");
        }
        if (users.isEmpty() || users.size() > MAX_MEMBERS) {
            throw invalid(
                    "请选择 1–"
                            + MAX_MEMBERS
                            + " 位"
                            + (selected.contains(Channel.EMAIL) ? "接收人" : "企业消息接收人"));
        }
        List<String> problems = new ArrayList<>();
        for (Channel c : selected) {
            for (String user : users) {
                String why = problem(tenant, user, c);
                if (why != null) {
                    problems.add(user + " " + why);
                }
            }
        }
        if (!problems.isEmpty()) {
            throw invalid("无法投递：" + String.join("、", new LinkedHashSet<>(problems)));
        }
        return List.copyOf(users);
    }

    /** 邮箱对应的账号。没有账号或对应多个账号时无法确定按谁的权限生成，因此拒绝。 */
    private List<String> accounts(String tenant, List<String> emails) {
        if (emails.isEmpty()) {
            return List.of();
        }
        MailQueue.validate(emails);
        Map<String, List<String>> users = byEmail(tenant);
        List<String> unknown =
                emails.stream()
                        .filter(e -> users.getOrDefault(key(e), List.of()).size() != 1)
                        .toList();
        if (!unknown.isEmpty()) {
            throw invalid("以下邮箱没有唯一对应的账号，不能按收件人权限生成：" + String.join("、", unknown));
        }
        return emails.stream().map(e -> users.get(key(e)).getFirst()).toList();
    }

    private List<String> external(String tenant, List<String> emails) {
        Map<String, List<String>> users = byEmail(tenant);
        List<String> outside = emails.stream().filter(e -> !users.containsKey(key(e))).toList();
        List<String> refused =
                outside.stream()
                        .filter(e -> !domains.contains(key(e).substring(e.lastIndexOf('@') + 1)))
                        .toList();
        if (!refused.isEmpty()) {
            throw invalid("以下邮箱没有对应的账号，且域名不在允许范围内：" + String.join("、", refused));
        }
        return outside;
    }

    private Map<String, List<String>> byEmail(String tenant) {
        Map<String, List<String>> out = new HashMap<>();
        for (UserProfile p : directory.list(tenant)) {
            String email = p.email();
            if (email != null && !email.isBlank()) {
                out.computeIfAbsent(key(email), k -> new ArrayList<>()).add(p.userId());
            }
        }
        return out;
    }

    private static String key(String email) {
        return email.strip().toLowerCase(Locale.ROOT);
    }

    /**
     * 按收件人权限生成周报时该收件人的身份。
     *
     * @throws ReportSkipped 账号不可用，或没有一个渠道能收到消息
     */
    public Scope identity(ReportSchedule schedule, String user) {
        String tenant = schedule.owner().tenant();
        Set<String> why = new LinkedHashSet<>();
        for (Channel c : schedule.channels()) {
            String problem = problem(tenant, user, c);
            if (problem == null) {
                return directory.find(tenant, user).orElseThrow().scope();
            }
            why.add(problem);
        }
        throw new ReportSkipped(String.join("、", why));
    }

    /** 接收人在用户目录中的邮箱。调用前须确认邮件渠道可用。 */
    String email(String tenant, String user) {
        return Objects.requireNonNull(directory.find(tenant, user).orElseThrow().email());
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
        if (!channel.external()) {
            String email = profile.get().email();
            return email == null || email.isBlank() ? "没有邮箱" : null;
        }
        if (!pushReady()) {
            return "未配置站内链接的访问地址";
        }
        return push.route(tenant, user, channel).isEmpty() ? "未绑定" + channel.label() : null;
    }

    /** 机器人地址，只用于在同一次运行内合并重复消息，不得记录或返回给用户。 */
    String robot(String tenant, String user, Channel channel) {
        return push.route(tenant, user, channel).orElseThrow().url();
    }

    /** 该渠道的机器人是否还绑定了其他用户。 */
    boolean sharesRobot(String tenant, String user, Channel channel) {
        return push.shared(tenant, user, channel);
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
                throw invalid("报告不支持所选的投递渠道");
            }
            out.add(c);
        }
        return out.stream().sorted().toList();
    }

    private static BiException invalid(String message) {
        return new BiException(ErrorCode.INVALID_REQUEST, message);
    }
}
