package io.staffos.query;

import io.staffos.query.result.QueryResult;

/** 构造精确取数的边界样例，不给业务代码开放包装聊天预览的入口。 */
public final class QueryRowsFixture {
    private QueryRowsFixture() {}

    public static QueryRows page(QueryResult result) {
        return new QueryRows(result, null);
    }
}
