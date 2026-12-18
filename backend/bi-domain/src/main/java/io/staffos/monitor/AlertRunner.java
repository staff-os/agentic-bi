package io.staffos.monitor;

import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.common.directory.UserProfile;
import io.staffos.monitor.AlertEvaluator.Check;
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
import java.util.List;
import java.util.function.Function;

/** Checks an alert rule for each recipient with their permissions and sends what fired. */
final class AlertRunner {
  private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("MM-dd");

  private final AlertEvaluator evaluator;
  private final Deliverer deliverer;

  AlertRunner(AlertEvaluator evaluator, Deliverer deliverer) {
    this.evaluator = evaluator;
    this.deliverer = deliverer;
  }

  RunOutcome run(
      MonitorItem item,
      Function<String, UserProfile> recipients,
      LocalDate today,
      List<MessageBlock> footer) {
    AlertSpec spec = (AlertSpec) item.spec();
    List<RecipientResult> results = new ArrayList<>();
    for (String user : spec.recipients()) {
      UserProfile p;
      try {
        p = recipients.apply(user);
      } catch (BiException e) {
        results.add(new RecipientResult(user, Status.SKIPPED, e.getMessage()));
        continue;
      }
      results.add(check(item, spec, p, today, footer));
    }
    return RunOutcome.of(results, true);
  }

  private RecipientResult check(
      MonitorItem item, AlertSpec spec, UserProfile p, LocalDate today, List<MessageBlock> footer) {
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
      return new RecipientResult(p.userId(), Status.QUIET, null);
    }
    List<String> names = new ArrayList<>();
    for (Check c : fired) {
      String key =
          "alert:" + item.id() + ":" + o.start() + ":" + (c.member() == null ? "*" : c.member());
      String title = "【告警】" + item.name() + (c.member() == null ? "" : " · " + c.member());
      deliverer.deliver(
          p,
          spec.channels(),
          InboxMessage.Kind.ALERT,
          item.id(),
          key,
          title,
          withFooter(body(item, spec, o, c), footer));
      names.add(describe(spec, o.metric(), c));
    }
    return new RecipientResult(p.userId(), Status.TRIGGERED, String.join("、", names));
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
    Double threshold = spec.condition().value();
    blocks.add(
        MessageBlock.text(
            null,
            "条件：" + spec.condition().label(threshold == null ? "" : Values.cell(threshold, m))));
    return new MessageBody(
        blocks,
        List.of(
            new MessageAction("ask", "分析原因", question(spec, m, c)),
            new MessageAction("open_item", "查看告警规则", item.id())));
  }

  /** {@code ¥312.50万 · 周环比 -27.90%（上期 ¥433.20万）}. */
  static String figure(AlertSpec spec, OutputColumn m, Check c) {
    String v = Values.cell(c.value(), m);
    Double rate = c.rate();
    if (spec.condition().kind() == Condition.Kind.CHANGE && rate != null) {
      return v
          + " · "
          + Condition.compareLabel(spec.condition().compare())
          + " "
          + Values.percent(rate)
          + "（对比期 "
          + Values.cell(c.base(), m)
          + "）";
    }
    return v;
  }

  /** The question that starts an attribution analysis, e.g. {@code 为什么上周华东GMV下滑了}. */
  static String question(AlertSpec spec, OutputColumn m, Check c) {
    String head =
        "为什么" + spec.grain().phrase() + (c.member() == null ? "" : c.member()) + m.label();
    if (spec.condition().kind() == Condition.Kind.CHANGE) {
      Double rate = c.rate();
      return head + (rate != null && rate < 0 ? "下滑了" : "上涨了");
    }
    String op = spec.condition().op();
    return head + (op != null && op.startsWith("<") ? "偏低" : "偏高");
  }

  /** {@code 华东（-27.90%）} for the run record. */
  static String describe(AlertSpec spec, OutputColumn m, Check c) {
    String who = c.member() == null ? m.label() : c.member();
    Double rate = c.rate();
    String what =
        spec.condition().kind() == Condition.Kind.CHANGE && rate != null
            ? Values.percent(rate)
            : Values.cell(c.value(), m);
    return who + "（" + what + "）";
  }
}
