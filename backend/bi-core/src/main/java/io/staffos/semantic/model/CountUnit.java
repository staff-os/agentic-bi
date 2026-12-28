package io.staffos.semantic.model;

import java.util.Set;
import org.jspecify.annotations.Nullable;

/** 可按相同计数单位逐行计价。仅说明单位类型，不证明可加性，也不允许跨包装换算。 */
public final class CountUnit {
    private static final Set<String> UNITS =
            Set.of(
                    "件", "个", "晚", "间夜", "间", "席", "台", "套", "箱", "盒", "瓶", "包", "只", "条", "张", "份",
                    "笔", "单", "次", "人次", "辆", "车次", "节", "课时", "堂", "本", "册", "部", "架", "支", "枚",
                    "粒", "片", "根", "双", "把", "卷", "批", "床", "股", "头", "棵", "株", "幅", "块", "点", "页",
                    "袋", "段", "句", "束", "场", "班", "轮", "趟");

    private CountUnit() {}

    public static boolean recognized(@Nullable String unit) {
        return unit != null && UNITS.contains(unit);
    }
}
