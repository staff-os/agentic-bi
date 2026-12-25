package io.staffos.query.compile;

import java.util.List;

/**
 * 读取一个维度实际取值的查询，已套用当前用户的行权限。
 *
 * @param dataSource 数据源
 * @param sql 只选取一列的去重查询
 * @param params 绑定参数
 */
public record ValueQuery(String dataSource, String sql, List<Object> params) {
    public ValueQuery {
        params = List.copyOf(params);
    }
}
