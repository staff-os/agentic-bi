package io.staffos.guidance;

import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.common.Ids;
import io.staffos.common.Scope;
import io.staffos.semantic.model.SemanticModel;
import io.staffos.semantic.model.UsageRule;
import io.staffos.semantic.service.SemanticRepository;
import io.staffos.semantic.service.SemanticSearch;
import java.time.LocalDate;
import java.util.Comparator;
import java.util.List;
import org.jspecify.annotations.Nullable;

/** Usage rules of the caller's tenant, kept by its data stewards. */
public final class UsageRuleService {
  /** Rules one tenant may have. */
  static final int MAX_RULES = 100;

  /** Longest text; it is read next to a figure. */
  public static final int MAX_TEXT = 200;

  private static final int MAX_TARGETS = 20;

  private final SemanticRepository semantics;

  public UsageRuleService(SemanticRepository semantics) {
    this.semantics = semantics;
  }

  /**
   * A rule as a steward writes it.
   *
   * @param text what to tell the reader
   * @param metrics metric keys it is about
   * @param dimensions dimension keys it is about, as a split or a filter
   * @param from first day of the data it is about
   * @param to last day of the data it is about
   * @param level how strongly it is said
   */
  public record Draft(
      String text,
      List<String> metrics,
      List<String> dimensions,
      @Nullable LocalDate from,
      @Nullable LocalDate to,
      UsageRule.Level level) {
    public Draft {
      metrics = io.staffos.common.Copies.list(metrics);
      dimensions = io.staffos.common.Copies.list(dimensions);
    }
  }

  /** The tenant's rules, the strongest first. Those about something hidden are left out. */
  public List<UsageRule> list(Scope steward) {
    requireSteward(steward);
    SemanticModel model = semantics.current();
    return model.rules(steward.tenant()).stream()
        .filter(r -> visible(r.metrics(), r.dimensions(), model, steward))
        .sorted(Comparator.comparing(UsageRule::level).thenComparing(UsageRule::text))
        .toList();
  }

  public UsageRule add(Draft draft, Scope steward) {
    return save(Ids.newId("rule"), draft, steward, false);
  }

  public UsageRule change(String id, Draft draft, Scope steward) {
    return save(id, draft, steward, true);
  }

  public void remove(String id, Scope steward) {
    requireSteward(steward);
    semantics.update(b -> {
      own(id, semantics.current(), steward);
      return b.removeRule(id);
    });
  }

  private UsageRule save(String id, Draft d, Scope steward, boolean existing) {
    requireSteward(steward);
    String text = d.text().strip();
    if (text.isEmpty() || text.length() > MAX_TEXT) {
      throw invalid("说明为 1–" + MAX_TEXT + " 字");
    }
    if (d.metrics().isEmpty() && d.dimensions().isEmpty()) {
      throw invalid("请至少选择一个指标或维度");
    }
    if (d.level() == UsageRule.Level.BLOCK && d.metrics().isEmpty()) {
      throw invalid("拦截必须指定指标");
    }
    if (d.metrics().size() > MAX_TARGETS || d.dimensions().size() > MAX_TARGETS) {
      throw invalid("指标和维度各不能超过 " + MAX_TARGETS + " 个");
    }
    LocalDate from = d.from();
    LocalDate to = d.to();
    if (from != null && to != null && to.isBefore(from)) {
      throw invalid("结束日期不能早于开始日期");
    }
    UsageRule rule =
        new UsageRule(
            id,
            steward.tenant(),
            text,
            d.metrics().stream().distinct().toList(),
            d.dimensions().stream().distinct().toList(),
            from,
            to,
            d.level(),
            steward.userId());
    semantics.update(b -> {
      SemanticModel model = semantics.current();
      if (existing) {
        own(id, model, steward);
      } else if (model.rules(steward.tenant()).size() >= MAX_RULES) {
        throw new BiException(ErrorCode.CONFLICT, "使用说明最多 " + MAX_RULES + " 条，请先删除不再需要的");
      }
      if (!rule.metrics().stream().allMatch(k -> model.metric(k).isPresent())
          || !rule.dimensions().stream().allMatch(k -> model.dimension(k).isPresent())
          || !visible(rule.metrics(), rule.dimensions(), model, steward)) {
        throw invalid("所选指标或维度不存在，或你无权查看");
      }
      return b.putRule(rule);
    });
    return rule;
  }

  private static void own(String id, SemanticModel model, Scope steward) {
    model
        .rule(id)
        .filter(r -> r.tenant().equals(steward.tenant()))
        .filter(r -> visible(r.metrics(), r.dimensions(), model, steward))
        .orElseThrow(() -> new BiException(ErrorCode.NOT_FOUND, "这条说明不存在，请刷新"));
  }

  private static boolean visible(
      List<String> metrics, List<String> dimensions, SemanticModel model, Scope scope) {
    return metrics.stream()
            .flatMap(k -> model.metric(k).stream())
            .allMatch(m -> SemanticSearch.visible(model, m.domain(), scope))
        && dimensions.stream()
            .flatMap(k -> model.dimension(k).stream())
            .allMatch(d -> SemanticSearch.visible(model, d.domain(), scope));
  }

  private static BiException invalid(String message) {
    return new BiException(ErrorCode.INVALID_REQUEST, message);
  }

  private static void requireSteward(Scope s) {
    if (!s.hasRole(Scope.DATA_STEWARD) && !s.isAdmin()) {
      throw new BiException(ErrorCode.PERMISSION_DENIED, "只有数据管理员可以管理使用说明");
    }
  }
}
