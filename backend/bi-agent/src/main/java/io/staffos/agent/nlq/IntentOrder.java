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
            List<String> metricKeys,
            List<String> dimKeys,
            @Nullable String grain,
            @Nullable String compare,
            @Nullable String calc,
            List<Threshold> thresholds) {}

    static OrderPlan inheritOrder(
            String question,
            OrderPlan order,
            SemanticIntent.QuerySpec spec,
            Turn turn,
            boolean followUp,
            OrderContext ctx) {
        QuestionFrame prev = turn.previous();
        if (!followUp
                || prev == null
                || !spec.orderBy().isEmpty()
                || spec.limit() != null
                || IntentFilterBinder.hasOrderDropCue(question)) {
            return order;
        }
        if (ctx.dimKeys().isEmpty() && ctx.grain() == null) {
            return order;
        }
        if (prev.top() != null && canInheritTop(prev, ctx)) {
            return new OrderPlan(prev.top(), prev.ascending(), prev.by(), null);
        }
        String prevSorted = prev.extra().sorted();
        if (prevSorted != null && canInheritUnlimitedSort(ctx)) {
            return new OrderPlan(null, false, null, prevSorted);
        }
        return order;
    }

    private static boolean canInheritTop(QuestionFrame prev, OrderContext ctx) {
        boolean metricFits =
                QuestionFrame.RATIO.equals(ctx.calc())
                        ? QuestionFrame.RATIO.equals(prev.calc())
                        : !ctx.metricKeys().isEmpty()
                                && (prev.metrics().isEmpty()
                                        || prev.metrics()
                                                .getFirst()
                                                .equals(ctx.metricKeys().getFirst())
                                        || ctx.metricKeys().size() == 1);
        boolean byFits =
                prev.by() == null
                        || (ctx.compare() != null
                                && (!QuestionFrame.AMOUNT.equals(prev.by())
                                        || !QuestionFrame.RATIO.equals(ctx.calc())));
        return metricFits && byFits;
    }

    private static boolean canInheritUnlimitedSort(OrderContext ctx) {
        return ctx.metricKeys().size() == 1
                && ctx.calc() == null
                && ctx.thresholds().stream().noneMatch(t -> t.derived() != null)
                && (ctx.grain() != null ? ctx.dimKeys().isEmpty() : !ctx.dimKeys().isEmpty());
    }

    static OrderPlan verifyOrder(
            List<SemanticIntent.OrderIntent> orderBy,
            @Nullable Integer limit,
            List<SemanticIntent.DerivedIntent> derived,
            List<String> metricKeys,
            List<String> dimKeys,
            @Nullable String grain,
            @Nullable String compare,
            @Nullable String calc,
            List<Threshold> thresholds) {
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
        SemanticIntent.OrderIntent primary = orderBy.getFirst();
        if (limit == null && grain != null && "period".equals(primary.field()) && !primary.desc()) {
            return new OrderPlan(null, false, null, null);
        }
        String by = resolveOrderByChange(primary.field(), compare, metricKeys, derived, calc);
        boolean metricOrder =
                by != null
                        || metricKeys.contains(primary.field())
                        || QuestionFrame.RATIO.equals(calc)
                                && QuestionFrame.RATIO_COLUMN.equals(primary.field());
        if (!metricOrder && !dimKeys.contains(primary.field())) {
            throw new VerificationException("排序字段 " + primary.field() + " 必须是已选指标或分组维度");
        }
        if (limit != null) {
            if (!metricOrder) {
                throw new VerificationException("带 limit 的排名排序字段必须是指标或计算列");
            }
            verifyRankingTarget(primary.field(), by, metricKeys, calc);
            return new OrderPlan(limit, !primary.desc(), by, null);
        }
        return verifyUnlimitedSort(primary, by, metricKeys, dimKeys, grain, calc, thresholds);
    }

    private static OrderPlan verifyUnlimitedSort(
            SemanticIntent.OrderIntent primary,
            @Nullable String by,
            List<String> metricKeys,
            List<String> dimKeys,
            @Nullable String grain,
            @Nullable String calc,
            List<Threshold> thresholds) {
        if (by != null) {
            throw new VerificationException("按对比变化列 " + primary.field() + " 排序必须同时指定 limit");
        }
        boolean canKeep =
                metricKeys.size() == 1
                        && metricKeys.getFirst().equals(primary.field())
                        && calc == null
                        && thresholds.stream().noneMatch(t -> t.derived() != null)
                        && (grain != null ? dimKeys.isEmpty() : !dimKeys.isEmpty());
        if (!canKeep) {
            throw new VerificationException(
                    "无 limit 排序当前仅支持单指标分组或纯时序按该指标排序，无法保留按 " + primary.field() + " 的无上限排序");
        }
        return new OrderPlan(null, false, null, primary.desc() ? Extra.HIGHEST : Extra.LOWEST);
    }

    private static void verifyRankingTarget(
            String field, @Nullable String by, List<String> metricKeys, @Nullable String calc) {
        if (by != null) {
            return;
        }
        if (QuestionFrame.RATIO.equals(calc)) {
            if (!QuestionFrame.RATIO_COLUMN.equals(field)) {
                throw new VerificationException("比率排名只能按 " + QuestionFrame.RATIO_COLUMN + " 排序");
            }
            return;
        }
        if (!metricKeys.isEmpty() && !metricKeys.getFirst().equals(field)) {
            throw new VerificationException(
                    "按指标 "
                            + field
                            + " 排名时必须将其放在 metrics 首位，不能静默改按 "
                            + metricKeys.getFirst()
                            + " 排名");
        }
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
