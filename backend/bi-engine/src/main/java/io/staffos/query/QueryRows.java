package io.staffos.query;

import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.query.result.QueryResult;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/** 整页或全量取数。只有查询引擎能构造，聊天预览不能作为计算输入。 */
public final class QueryRows {
    private final QueryResult result;
    private final boolean complete;

    /**
     * 仅在全量回放时传入原问句的显式条数，表示用户要的就是前 N 名。
     * 看板和下钻工具的保护性上限不能当作原问句的要求。
     */
    QueryRows(QueryResult result, @Nullable Integer requestedLimit) {
        this.result = result;
        complete =
                result.rowCount() == result.rows().size()
                        && (!result.truncated()
                                || requestedLimit != null && requestedLimit == result.rowCount());
    }

    /** 展示整页及其元数据。取值过多时保留原有的截断提示。 */
    public QueryResult result() {
        return result;
    }

    public boolean complete() {
        return complete;
    }

    /** 分析台的前 N 行窗口和试算分组可以展示截断页，但不能漏掉本页中的任何行。 */
    public List<Map<String, Object>> pageRows() {
        if (result.rows().size() != result.rowCount()) {
            throw new BiException(ErrorCode.RESULT_TOO_LARGE, "未能读取整页数据，请缩小筛选范围后再计算");
        }
        return result.rows();
    }

    /** 跨行合计和贡献度必须基于全部请求行。 */
    public List<Map<String, Object>> rows() {
        if (!complete) {
            throw new BiException(ErrorCode.RESULT_TOO_LARGE, "取数不完整，请缩小筛选范围后再计算");
        }
        return result.rows();
    }
}
