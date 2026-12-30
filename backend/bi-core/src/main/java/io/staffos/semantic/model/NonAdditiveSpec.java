package io.staffos.semantic.model;

import io.staffos.common.Copies;
import java.util.List;

/**
 * 半累加指标的精细化窗口配置：在非可加维度（通常是快照日期）上按 {@code windowGroupings} 分组取最大或最小快照行， 再对外层执行聚合汇总（如按仓库+商品分别取最新库存后求和）。
 *
 * @param dimension 非可加字段键（通常是时间/快照字段键）
 * @param choice 取最新（MAX）或最早（MIN）快照
 * @param windowGroupings 窗口分组字段键列表（为空时按查询维度分组）
 */
public record NonAdditiveSpec(String dimension, WindowChoice choice, List<String> windowGroupings) {
    public enum WindowChoice {
        MAX,
        MIN
    }

    public NonAdditiveSpec {
        choice = choice == null ? WindowChoice.MAX : choice;
        windowGroupings = Copies.list(windowGroupings);
    }
}
