package io.staffos.semantic.model;

import io.staffos.common.Copies;
import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * 独立可复用的逻辑视图（一等语义资产）。基于只读 SQL 定义，经 Schema 强校验后可作为多个数据集、维度或本体对象的来源。
 *
 * @param key 视图英文标识（租户内唯一，字母或下划线开头）
 * @param name 显示名称
 * @param description 业务说明
 * @param domain 所属业务域标识
 * @param dataSource 数据源标识
 * @param sql 只读 SELECT/WITH SQL
 * @param columns 经引擎核对的输出列清单
 * @param owner 负责人
 * @param revision 版本号（乐观锁）
 */
public record LogicalView(
        String key,
        String name,
        String description,
        String domain,
        String dataSource,
        String sql,
        List<ViewColumn> columns,
        String owner,
        long revision) {
    public LogicalView {
        description = description == null ? "" : description;
        columns = Copies.list(columns);
        owner = owner == null ? "" : owner;
    }

    /** 逻辑视图的一列输出定义。 */
    public record ViewColumn(
            String name, String dataType, @Nullable String description, boolean visible) {
        public ViewColumn {
            description = description == null ? "" : description;
        }
    }
}
