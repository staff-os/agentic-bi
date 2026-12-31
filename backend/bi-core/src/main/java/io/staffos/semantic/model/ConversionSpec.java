package io.staffos.semantic.model;

import java.util.Locale;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/**
 * 漏斗转化指标定义：计算从基准指标（漏斗起点）到转化指标（漏斗终点）在指定时间窗口内的转化数或转化率。
 *
 * @param baseMetric 基准原子指标键
 * @param conversionMetric 转化原子指标键
 * @param mode 关联模式：DIMENSION（共用维度键）或 ENTITY（已发布本体关系）
 * @param joinDimension 关联维度键（DIMENSION 模式必填）
 * @param entityRelationId 已发布本体关系 ID（ENTITY 模式必填）
 * @param calc 计算结果：RATE（转化率）或 COUNT（转化数）
 * @param windowType WINDOW（基准事件后 N 单位内转化）或 OFFSET（基准事件后第 N 单位转化）
 * @param windowValue 时间窗口数值（正整数）
 * @param windowUnit 时间窗口单位：hour | day | week | month
 */
public record ConversionSpec(
        String baseMetric,
        String conversionMetric,
        MatchMode mode,
        @Nullable String joinDimension,
        @Nullable String entityRelationId,
        CalcMode calc,
        WindowType windowType,
        int windowValue,
        String windowUnit) {
    private static final Set<String> UNITS = Set.of("hour", "day", "week", "month");

    public enum MatchMode {
        DIMENSION,
        ENTITY
    }

    public enum CalcMode {
        RATE,
        COUNT
    }

    public enum WindowType {
        WINDOW,
        OFFSET
    }

    public ConversionSpec {
        mode = mode == null ? MatchMode.DIMENSION : mode;
        calc = calc == null ? CalcMode.RATE : calc;
        windowType = windowType == null ? WindowType.WINDOW : windowType;
        windowUnit = windowUnit == null ? "day" : windowUnit.strip().toLowerCase(Locale.ROOT);
        if (windowValue <= 0) {
            throw new IllegalArgumentException("转化时间窗口必须为正整数");
        }
        if (!UNITS.contains(windowUnit)) {
            throw new IllegalArgumentException("转化时间窗口单位仅支持 hour/day/week/month");
        }
    }
}
