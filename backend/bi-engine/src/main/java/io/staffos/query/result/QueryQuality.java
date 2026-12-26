package io.staffos.query.result;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.time.LocalDate;
import java.util.List;
import org.jspecify.annotations.Nullable;

/** 此次取数的主表检查摘要，不携带字段、样本、业务行数或其他租户的检查信息。 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record QueryQuality(
        Outcome outcome,
        Coverage coverage,
        @Nullable Long checkedDays,
        @Nullable Long requestedDays,
        @Nullable LocalDate lastCheckedDay,
        String decision,
        List<String> reasons,
        @Nullable String checkRef) {
    public QueryQuality(
            Outcome outcome,
            Coverage coverage,
            @Nullable Long checkedDays,
            @Nullable Long requestedDays,
            @Nullable LocalDate lastCheckedDay,
            String decision,
            List<String> reasons) {
        this(
                outcome,
                coverage,
                checkedDays,
                requestedDays,
                lastCheckedDay,
                decision,
                reasons,
                null);
    }

    public QueryQuality referenced(String ref) {
        return new QueryQuality(
                outcome,
                coverage,
                checkedDays,
                requestedDays,
                lastCheckedDay,
                decision,
                reasons,
                ref);
    }

    public enum Outcome {
        UNCHECKED,
        UNKNOWN,
        PASS,
        FAIL
    }

    public enum Coverage {
        UNKNOWN,
        NONE,
        PARTIAL,
        FULL
    }

    public QueryQuality {
        reasons = List.copyOf(reasons);
    }

    /** 未知范围或多数据集时不把不同分支的日期数相加。 */
    public static QueryQuality summary(Outcome outcome, Coverage coverage, List<String> reasons) {
        return new QueryQuality(outcome, coverage, null, null, null, "NOTICE", reasons);
    }

    public boolean held() {
        return "HOLD".equals(decision);
    }

    public QueryQuality hold(String reason) {
        var next = new java.util.ArrayList<>(reasons);
        if (!next.contains(reason)) {
            next.add(reason);
        }
        return new QueryQuality(
                outcome,
                coverage,
                checkedDays,
                requestedDays,
                lastCheckedDay,
                "HOLD",
                next,
                checkRef);
    }

    public static @Nullable QueryQuality combine(List<QueryQuality> parts) {
        if (parts.isEmpty()) {
            return null;
        }
        if (parts.size() == 1) {
            return parts.getFirst();
        }
        var outcomes = parts.stream().map(QueryQuality::outcome).toList();
        var worst =
                outcomes.contains(Outcome.FAIL)
                        ? Outcome.FAIL
                        : outcomes.contains(Outcome.UNKNOWN)
                                ? Outcome.UNKNOWN
                                : outcomes.contains(Outcome.UNCHECKED)
                                        ? Outcome.UNCHECKED
                                        : Outcome.PASS;
        List<Coverage> cover = parts.stream().map(QueryQuality::coverage).distinct().toList();
        var range =
                cover.contains(Coverage.UNKNOWN)
                        ? Coverage.UNKNOWN
                        : cover.size() == 1 ? cover.getFirst() : Coverage.PARTIAL;
        var total =
                summary(
                        worst,
                        range,
                        parts.stream().flatMap(p -> p.reasons().stream()).distinct().toList());
        return parts.stream().anyMatch(QueryQuality::held)
                ? total.hold("REQUIRED_STEP_HELD")
                : total;
    }

    /** 普通读者只看到风险类别，不透露检查字段、明细、组织或全表行数。 */
    public String note() {
        String status =
                switch (outcome) {
                    case UNCHECKED -> "未启用质量检查";
                    case UNKNOWN -> "暂时无法核实数据质量";
                    case FAIL -> "数据质量检查未通过";
                    case PASS -> coverage == Coverage.FULL ? "已配置的主表检查通过" : "仅已检查的部分通过";
                };
        if (coverage == Coverage.PARTIAL) {
            status += "，只覆盖部分日期或数据";
        }
        if (coverage == Coverage.NONE && outcome != Outcome.UNCHECKED) {
            status += "，本期没有适用的检查记录";
        }
        if (held()) {
            status += "，暂停自动结论和异常状态变更";
        }
        return status;
    }

    public boolean needsAttention() {
        return held()
                || outcome == Outcome.FAIL
                || outcome == Outcome.UNKNOWN
                || coverage == Coverage.PARTIAL;
    }

    public static QueryQuality unavailable() {
        return summary(Outcome.UNKNOWN, Coverage.UNKNOWN, List.of("CHECK_UNAVAILABLE"))
                .hold("POLICY_UNAVAILABLE");
    }
}
