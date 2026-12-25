package io.staffos.app.intelligence;

import io.staffos.semantic.graph.DependencyEdge;
import io.staffos.semantic.graph.GraphRef;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** 返回从变更对象反向可达的边，权限过滤统一放在上层。 */
interface GraphReader {
    Map<GraphRef, List<DependencyEdge>> read(ImpactGraph graph, Set<GraphRef> roots);

    GraphReader LOCAL = (graph, roots) -> graph.incoming;
}
