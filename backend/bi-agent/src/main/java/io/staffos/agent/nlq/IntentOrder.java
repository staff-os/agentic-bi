package io.staffos.agent.nlq;

import io.staffos.agent.nlq.IntentBindings.VerificationException;
import java.util.List;
import org.jspecify.annotations.Nullable;

/** 分开验证排名和全量排序，保留仍能沿用的排序依据。 */
final class IntentOrder {
    private IntentOrder() {}

    record OrderPlan(
            @Nullable Integer top,
            boolean ascending,
            @Nullable String by,
            @Nullable String sorted) {}

    record OrderContext(
            List<String> keys,
            List<String> dims,
            @Nullable String grain,
            @Nullable String compare,
            @Nullable String calc,
            List<Threshold> thresholds) {}

    static OrderPlan resolve(
            String q, SemanticIntent.QuerySpec spec, @Nullable QuestionFrame prev, OrderContext c) {
        var order = verifyOrder(spec, c);
        if (prev == null
                || !spec.orderBy().isEmpty()
                || spec.limit() != null
                || IntentFilterBinder.hasOrderDropCue(q)
                || c.dims().isEmpty() && c.grain() == null) {
            return order;
        }
        if (prev.top() != null && canInheritTop(prev, c.keys(), c.compare(), c.calc())) {
            return new OrderPlan(prev.top(), prev.ascending(), prev.by(), null);
        }
        String sorted = prev.extra().sorted();
        return sorted != null && canInheritUnlimitedSort(c)
                ? new OrderPlan(null, false, null, sorted)
                : order;
    }

    static boolean canInheritTop(
            QuestionFrame prev,
            List<String> keys,
            @Nullable String compare,
            @Nullable String calc) {
        if (prev.by() != null && compare == null) {
            return false;
        }
        if (QuestionFrame.RATIO.equals(calc)) {
            return QuestionFrame.RATIO.equals(prev.calc())
                    && !QuestionFrame.AMOUNT.equals(prev.by());
        }
        return !keys.isEmpty()
                && (keys.size() == 1
                        || prev.metrics().isEmpty()
                        || prev.metrics().getFirst().equals(keys.getFirst()));
    }

    private static boolean canInheritUnlimitedSort(OrderContext c) {
        return c.keys().size() == 1
                && c.calc() == null
                && c.thresholds().stream().noneMatch(t -> t.derived() != null)
                && (c.grain() != null ? c.dims().isEmpty() : !c.dims().isEmpty());
    }

    private static OrderPlan verifyOrder(SemanticIntent.QuerySpec spec, OrderContext c) {
        var limit = spec.limit();
        var orderBy = spec.orderBy();
        if (limit != null && (limit < 1 || limit > 500)) {
            throw new VerificationException("limit 必须在 1 到 500 之间");
        }
        if (orderBy.isEmpty()) {
            if (limit != null) {
                throw new VerificationException("指定 limit 排名条数时必须同时提供 order_by 排序字段");
            }
            return new OrderPlan(null, false, null, null);
        }
        if (orderBy.size() > 1) {
            throw new VerificationException("当前仅支持单个排序字段 order_by，不支持多字段复合排序");
        }
        var p = orderBy.getFirst();
        if (limit == null && c.grain() != null && "period".equals(p.field()) && !p.desc()) {
            return new OrderPlan(null, false, null, null);
        }
        String by =
                resolveOrderByChange(p.field(), c.compare(), c.keys(), spec.derived(), c.calc());
        if (limit != null) {
            var exp =
                    QuestionFrame.RATIO.equals(c.calc())
                            ? QuestionFrame.RATIO_COLUMN
                            : c.keys().getFirst();
            if (by == null && !exp.equals(p.field())) {
                throw new VerificationException("排序字段 " + p.field() + " 必须是比率列或 metrics 首位的指标");
            }
            return new OrderPlan(limit, !p.desc(), by, null);
        }
        return verifyUnlimitedSort(p, by, c);
    }

    private static OrderPlan verifyUnlimitedSort(
            SemanticIntent.OrderIntent primary, @Nullable String by, OrderContext c) {
        if (by != null) {
            throw new VerificationException("按对比变化列 " + primary.field() + " 排序必须同时指定 limit");
        }
        if (!canInheritUnlimitedSort(c) || !c.keys().getFirst().equals(primary.field())) {
            throw new VerificationException(
                    "无 limit 排序当前仅支持单指标分组或纯时序按该指标排序，无法保留按 " + primary.field() + " 的无上限排序");
        }
        return new OrderPlan(null, false, null, primary.desc() ? Extra.HIGHEST : Extra.LOWEST);
    }

    private static @Nullable String resolveOrderByChange(
            String field,
            @Nullable String compare,
            List<String> metricKeys,
            List<SemanticIntent.DerivedIntent> derived,
            @Nullable String calc) {
        if (compare == null) {
            return null;
        }
        String first = metricKeys.getFirst();
        boolean ratio = QuestionFrame.RATIO.equals(calc);
        String base = ratio ? QuestionFrame.RATIO_COLUMN : first;
        if (!ratio
                && field.equals(first + "_delta")
                && derived.stream().anyMatch(d -> d.name().equals(first + "_delta"))) {
            return QuestionFrame.AMOUNT;
        }
        if (field.equals(base + "_" + compare)) {
            return Threshold.CHANGE;
        }
        if (field.equals(base + "_" + compare + "_diff")) {
            return Threshold.POINTS;
        }
        return null;
    }
}
