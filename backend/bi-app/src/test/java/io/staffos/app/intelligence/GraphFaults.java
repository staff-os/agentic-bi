package io.staffos.app.intelligence;

import java.util.Map;

/** 只对测试创建的隔离批次注入缺边故障。 */
public final class GraphFaults {
    private GraphFaults() {}

    public static void removeFilters(GraphIndex index, String ns) {
        index.query(
                "MATCH (a:BiRef {ns:$ns})-[r:BI_DEP]->() WHERE r.role='FILTER' DELETE r RETURN"
                        + " count(*)",
                Map.of("ns", ns),
                5);
    }

    public static void sync(GraphSyncJob job, String tenant) {
        job.sync(tenant);
    }
}
