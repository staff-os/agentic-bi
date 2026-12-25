package io.staffos.semantic.graph;

/** 使用者指向依赖对象，同一对节点可以有多个不同用途。 */
public record DependencyEdge(GraphRef source, GraphRef target, String role) {
    public String id() {
        return io.staffos.common.Hashing.sha256(source.id() + target.id() + role);
    }
}
