package io.staffos.goal;

import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.query.result.QueryQuality;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import org.jspecify.annotations.Nullable;

/** 月度正向金额目标。整月缺口和截至当日的进度差分别计算；不根据显示百分比判定达标。 */
public final class GoalProgress {
    private static final BigDecimal ZERO = new BigDecimal("0.00");

    private GoalProgress() {}

    public enum State {
        OK,
        NOT_STARTED,
        NO_TARGET,
        NO_ACTUAL,
        INCOMPLETE,
        HOLD,
        ZERO_TARGET
    }

    public enum Pace {
        BEHIND,
        ON_TRACK,
        AHEAD,
        NO_CURVE,
        REVIEW
    }

    public enum Control {
        NOT_REQUIRED,
        MATCHED,
        MISMATCH,
        PENDING
    }

    public enum Freshness {
        READY,
        UNKNOWN,
        LATE
    }

    public enum Risk {
        DATA_LATE,
        FRESHNESS_UNKNOWN,
        QUALITY_HOLD,
        QUALITY_WARNING,
        QUALITY_INCOMPLETE,
        CONTROL_FAILED,
        CONTROL_PENDING,
        INCOMPLETE_RESULT
    }

    /** 调用方须先证明实际与计划的权限、单位、组织绑定及统计日期相同。 */
    public record Facts(
            @Nullable BigDecimal amount,
            boolean complete,
            Freshness freshness,
            @Nullable QueryQuality quality,
            Control control) {
        public Facts {
            Objects.requireNonNull(freshness);
            Objects.requireNonNull(control);
        }

        public static Facts incomplete() {
            return new Facts(null, false, Freshness.UNKNOWN, null, Control.NOT_REQUIRED);
        }

        private List<Risk> risks() {
            List<Risk> risk = new ArrayList<>();
            if (!complete) {
                risk.add(Risk.INCOMPLETE_RESULT);
            }
            switch (freshness) {
                case UNKNOWN -> risk.add(Risk.FRESHNESS_UNKNOWN);
                case LATE -> risk.add(Risk.DATA_LATE);
                case READY -> {}
                default -> throw invalid();
            }
            if (quality == null
                    || quality.coverage() != QueryQuality.Coverage.FULL
                    || quality.outcome() == QueryQuality.Outcome.UNKNOWN
                    || quality.outcome() == QueryQuality.Outcome.UNCHECKED) {
                risk.add(Risk.QUALITY_INCOMPLETE);
            }
            if (quality != null) {
                if (quality.held()) {
                    risk.add(Risk.QUALITY_HOLD);
                } else if (quality.outcome() == QueryQuality.Outcome.FAIL) {
                    risk.add(Risk.QUALITY_WARNING);
                }
            }
            switch (control) {
                case MISMATCH -> risk.add(Risk.CONTROL_FAILED);
                case PENDING -> risk.add(Risk.CONTROL_PENDING);
                case NOT_REQUIRED, MATCHED -> {}
                default -> throw invalid();
            }
            return List.copyOf(risk);
        }

        private boolean held() {
            return freshness == Freshness.LATE
                    || quality != null && quality.held()
                    || control == Control.MISMATCH
                    || control == Control.PENDING;
        }
    }

    /** 所有金额均为基础单位的十进制文本，attainment 为小数比例。 */
    public record Result(
            State state,
            List<Risk> riskCodes,
            boolean automaticAllowed,
            @Nullable String actual,
            @Nullable String target,
            @Nullable String variance,
            @Nullable String remaining,
            @Nullable String excess,
            @Nullable String attainment,
            @Nullable String plannedToDate,
            @Nullable String paceVariance,
            @Nullable Pace pace) {
        public Result {
            riskCodes = List.copyOf(riskCodes);
        }
    }

    public static Result notStarted(@Nullable BigDecimal target) {
        return factsOnly(State.NOT_STARTED, List.of(), null, plan(target));
    }

    /** 日期属于计划月。只有该版本的明确曲线才可用于月中进度。 */
    public static Result calculate(
            YearMonth month,
            LocalDate throughDate,
            @Nullable BigDecimal target,
            @Nullable BigDecimal cumulative,
            Facts facts) {
        if (!month.equals(YearMonth.from(throughDate))) {
            throw invalid();
        }
        BigDecimal total = plan(target);
        BigDecimal planned = plan(cumulative);
        boolean end = throughDate.equals(month.atEndOfMonth());
        if (planned != null
                && (total == null
                        || planned.compareTo(total) > 0
                        || end && planned.compareTo(total) != 0)) {
            throw invalid();
        }
        var risk = facts.risks();
        if (!facts.complete()) {
            return factsOnly(State.INCOMPLETE, risk, null, total);
        }
        BigDecimal raw = facts.amount();
        BigDecimal actual = raw == null ? null : raw.setScale(2, RoundingMode.HALF_UP);
        if (total == null) {
            return factsOnly(State.NO_TARGET, risk, actual, null);
        }
        if (actual == null) {
            return factsOnly(State.NO_ACTUAL, risk, null, total);
        }
        if (facts.held()) {
            return factsOnly(State.HOLD, risk, actual, total);
        }
        return compare(actual, total, end ? total : planned, risk);
    }

    private static Result compare(
            BigDecimal actual, BigDecimal total, @Nullable BigDecimal planned, List<Risk> risk) {
        BigDecimal gap = actual.subtract(total);
        boolean zero = total.signum() == 0;
        BigDecimal reference = zero ? null : planned;
        Pace pace = zero ? null : pace(actual, planned, risk);
        return new Result(
                zero ? State.ZERO_TARGET : State.OK,
                risk,
                !zero && risk.isEmpty(),
                text(actual),
                text(total),
                text(gap),
                text(gap.negate().max(ZERO)),
                text(gap.max(ZERO)),
                zero ? null : text(actual.divide(total, 6, RoundingMode.HALF_UP)),
                text(reference),
                reference == null ? null : text(actual.subtract(reference)),
                pace);
    }

    private static Pace pace(BigDecimal actual, @Nullable BigDecimal planned, List<Risk> risk) {
        if (planned == null) {
            return Pace.NO_CURVE;
        }
        if (!risk.isEmpty()) {
            return Pace.REVIEW;
        }
        int sign = actual.compareTo(planned);
        if (sign == 0) {
            return Pace.ON_TRACK;
        }
        return sign < 0 ? Pace.BEHIND : Pace.AHEAD;
    }

    private static Result factsOnly(
            State state,
            List<Risk> risk,
            @Nullable BigDecimal actual,
            @Nullable BigDecimal target) {
        return new Result(
                state,
                risk,
                false,
                text(actual),
                text(target),
                null,
                null,
                null,
                null,
                null,
                null,
                null);
    }

    private static @Nullable String text(@Nullable BigDecimal amount) {
        return amount == null ? null : amount.toPlainString();
    }

    private static @Nullable BigDecimal plan(@Nullable BigDecimal amount) {
        if (amount == null) {
            return null;
        }
        if (amount.signum() < 0 || amount.scale() > 2 || amount.precision() - amount.scale() > 22) {
            throw invalid();
        }
        return amount.setScale(2, RoundingMode.UNNECESSARY);
    }

    private static BiException invalid() {
        return new BiException(ErrorCode.INVALID_REQUEST, "请核对目标月份、金额精度与累计计划");
    }
}
