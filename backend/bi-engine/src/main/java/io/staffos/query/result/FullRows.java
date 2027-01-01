package io.staffos.query.result;

import java.util.List;
import java.util.Map;

/**
 * 按查询的行数上限读出的全部行，区别于只给人看的预览。合计、贡献度、试算、对账和告警判断只接受这个类型，不能传入预览结果。
 *
 * <p>数据可能多于行数上限，此时 {@link #truncated()} 为 true，使用方必须拒绝计算或注明没有读全。
 *
 * @param result 完整结果，用于展示以及读取列、血缘和质量信息
 */
public record FullRows(QueryResult result) {

    public FullRows {
        if (result.rowCount() != result.rows().size()) {
            throw new IllegalArgumentException(
                    "只有预览行，不能用于计算：共 " + result.rowCount() + " 行，读到 " + result.rows().size() + " 行");
        }
    }

    public List<Map<String, Object>> rows() {
        return result.rows();
    }

    /** 达到行数上限，可能还有更多数据。 */
    public boolean truncated() {
        return result.truncated();
    }
}
