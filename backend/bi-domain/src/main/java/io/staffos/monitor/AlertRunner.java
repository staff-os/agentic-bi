package io.staffos.monitor;

import io.staffos.analysis.SeriesAnalytics.Latest;
import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.common.directory.UserProfile;
import io.staffos.monitor.AlertEvaluator.Check;
import io.staffos.monitor.AlertEvaluator.Finding;
import io.staffos.monitor.AlertEvaluator.Outcome;
import io.staffos.monitor.MessageBody.MessageAction;
import io.staffos.monitor.MessageBody.MessageBlock;
import io.staffos.monitor.MonitorRun.RecipientResult;
import io.staffos.monitor.MonitorRun.Status;
import io.staffos.monitor.MonitorSpec.AlertSpec;
import io.staffos.query.compile.OutputColumn;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import org.jspecify.annotations.Nullable;

/** Checks an alert rule for each recipient with their permissions and sends what fired. */
final class AlertRunner {
  private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("MM-dd");

  private final AlertEvaluator evaluator;
  private final Deliverer deliverer;
  private volatile @Nullable AlertAnalyses analyses;

  AlertRunner(AlertEvaluator evaluator, Deliverer deliverer) {
    this.evaluator = evaluator;
    this.deliverer = deliverer;
  }

  void use(AlertAnalyses automatic) {
    this.analyses = automatic;
  }

  /**
   * Runs a rule.
   *
   * @param late whether the data may be incomplete; figures are sent with a warning, not analyzed
   */
  RunOutcome run(
      MonitorItem item,
      Function<String, UserProfile> recipients,
      LocalDate today,
      List<MessageBlock> footer,
      boolean late) {
    AlertSpec spec = (AlertSpec) item.spec();
    AlertAnalyses automatic = analyses;
    AlertAnalyses.Batch batch = automatic == null ? null : automatic.batch(spec, late);
    List<RecipientResult> results = new ArrayList<>();
    for (String user : spec.recipients()) {
      UserProfile p;
      try {
        p = recipients.apply(user);
      } catch (BiException e) {
        results.add(new RecipientResult(user, Status.SKIPPED, e.getMessage()));
        continue;
      }
      results.add(check(item, spec, p, today, footer, batch));
    }
    RunOutcome out = RunOutcome.of(results, true);
    boolean unjudged =
        results.stream().anyMatch(r -> r.status() == Status.QUIET && r.note() != null);
    return out.status() == Status.QUIET && unjudged
        ? new RunOutcome(out.status(), out.summary() + "，异常波动未判断", out.results())
        : out;
  }

  private RecipientResult check(
      MonitorItem item,
      AlertSpec spec,
      UserProfile p,
      LocalDate today,
      List<MessageBlock> footer,
      AlertAnalyses.@Nullable Batch batch) {
    Outcome o;
    try {
      o = evaluator.evaluate(spec, p.scope(), today);
    } catch (BiException e) {
      if (e.code() == ErrorCode.PERMISSION_DENIED) {
        return new RecipientResult(p.userId(), Status.SKIPPED, "无权查看该指标");
      }
      return new RecipientResult(p.userId(), Status.FAILED, e.getMessage());
    } catch (RuntimeException e) {
      return new RecipientResult(p.userId(), Status.FAILED, "检查失败");
    }
    List<Check> fired = o.fired();
    if (fired.isEmpty()) {
      return new RecipientResult(p.userId(), Status.QUIET, unjudged(o));
    }
    List<String> names = new ArrayList<>();
    for (Check c : fired) {
      String key =
          "alert:" + item.id() + ":" + o.start() + ":" + (c.member() == null ? "*" : c.member());
      String title = "【告警】" + item.name() + (c.member() == null ? "" : " · " + c.member());
      List<MessageBlock> more = new ArrayList<>();
      MessageBlock why = batch == null ? null : batch.block(p, o, c);
      if (why != null) {
        more.add(why);
      }
      more.addAll(footer);
      deliverer.deliver(
          p,
          spec.channels(),
          InboxMessage.Kind.ALERT,
          item.id(),
          key,
          title,
          withFooter(body(item, spec, o, c), more));
      names.add(describe(spec, o.metric(), c));
    }
    String unjudged = unjudged(o);
    return new RecipientResult(
        p.userId(),
        Status.TRIGGERED,
        String.join("、", names) + (unjudged == null ? "" : "；" + unjudged));
  }

  /** {@code 异常波动未判断：华东、华南（历史数据不足，…）}, or null when everything was judged. */
  private static @Nullable String unjudged(Outcome o) {
    Map<String, List<String>> why = new LinkedHashMap<>();
    for (Check c : o.checks()) {
      String reason = c.unjudged();
      if (reason != null) {
        why.computeIfAbsent(reason, k -> new ArrayList<>())
            .add(c.member() == null ? "" : c.member());
      }
    }
    if (why.isEmpty()) {
      return null;
    }
    List<String> parts = new ArrayList<>();
    why.forEach((reason, members) -> {
      String who = String.join("、", members);
      parts.add(who.isEmpty() ? reason : who + "（" + reason + "）");
    });
    return "异常波动未判断：" + String.join("；", parts);
  }

  private static MessageBody withFooter(MessageBody body, List<MessageBlock> footer) {
    if (footer.isEmpty()) {
      return body;
    }
    List<MessageBlock> blocks = new ArrayList<>(body.blocks());
    blocks.addAll(footer);
    return new MessageBody(blocks, body.actions());
  }

  /** The message of one fired value. */
  static MessageBody body(MonitorItem item, AlertSpec spec, Outcome o, Check c) {
    OutputColumn m = o.metric();
    String member = c.member() == null ? "" : c.member();
    String period =
        spec.grain().phrase()
            + "（"
            + (o.start().equals(o.end())
                ? DAY.format(o.start())
                : DAY.format(o.start()) + " ~ " + DAY.format(o.end()))
            + "）";
    List<MessageBlock> blocks = new ArrayList<>();
    blocks.add(MessageBlock.kpi(period + member + " " + m.label(), figure(spec, m, c)));
    ConditionGroup g = spec.conditions();
    if (g.single()) {
      blocks.add(MessageBlock.text(null, "条件：" + g.label(v -> Values.cell(v, m))));
    } else {
      blocks.add(MessageBlock.text(null, "条件：" + g.match().label()));
      for (Finding f : c.findings()) {
        String state = f.met() ? "已满足" : f.reason() == null ? "未满足" : "无法判断";
        blocks.add(MessageBlock.text(null, state + " · " + line(f, m)));
      }
    }
    return new MessageBody(
        blocks,
        List.of(
            new MessageAction("ask", "分析原因", question(spec, m, c)),
            new MessageAction("open_item", "查看告警规则", item.id())));
  }

  /** {@code 周环比下降超过 5%：-9.64%（对比期 ¥509.90万）}. */
  private static String line(Finding f, OutputColumn m) {
    String detail = f.detail(m);
    return f.condition().label(v -> Values.cell(v, m)) + (detail == null ? "" : "：" + detail);
  }

  /**
   * {@code ¥312.50万 · 周环比 -27.90%（对比期 ¥433.20万）}; rules with several conditions list their figures
   * below instead.
   */
  static String figure(AlertSpec spec, OutputColumn m, Check c) {
    String v = Values.cell(c.value(), m);
    if (!spec.conditions().single()) {
      return v;
    }
    Finding f = c.findings().get(0);
    String detail = f.detail(m);
    if (detail == null) {
      return v;
    }
    return v
        + " · "
        + (f.condition().kind() == Condition.Kind.CHANGE
            ? Condition.compareLabel(f.condition().compare()) + " "
            : "")
        + detail;
  }

  /** The question that starts an attribution analysis, e.g. {@code 为什么上周华东GMV下滑了}. */
  static String question(AlertSpec spec, OutputColumn m, Check c) {
    String head =
        "为什么" + spec.grain().phrase() + (c.member() == null ? "" : c.member()) + m.label();
    // The conditions that fired say which way it went; a change says it best.
    Finding change = c.met(Condition.Kind.CHANGE);
    if (change != null) {
      Double rate = change.rate();
      return head + (rate != null && rate < 0 ? "下滑了" : "上涨了");
    }
    Finding anomaly = c.met(Condition.Kind.ANOMALY);
    if (anomaly != null) {
      Latest latest = anomaly.latest();
      return head + (latest != null && latest.score() < 0 ? "下滑了" : "上涨了");
    }
    Finding threshold = c.met(Condition.Kind.THRESHOLD);
    String op = threshold == null ? null : threshold.condition().op();
    return head + (op != null && op.startsWith("<") ? "偏低" : "偏高");
  }

  /**
   * {@code 华东（-27.90%）} for the run record; with an anomaly or several conditions, the value and
   * every condition that held.
   */
  static String describe(AlertSpec spec, OutputColumn m, Check c) {
    String who = c.member() == null ? m.label() : c.member();
    String value = Values.cell(c.value(), m);
    if (!spec.conditions().single()) {
      return who
          + "（"
          + value
          + "；"
          + String.join("；", c.met().stream().map(f -> line(f, m)).toList())
          + "）";
    }
    Finding f = c.findings().get(0);
    Double rate = f.rate();
    String what =
        switch (f.condition().kind()) {
          case CHANGE -> rate == null ? value : Values.percent(rate);
          case ANOMALY -> value + "，" + f.detail(m);
          case THRESHOLD -> value;
        };
    return who + "（" + what + "）";
  }
}
