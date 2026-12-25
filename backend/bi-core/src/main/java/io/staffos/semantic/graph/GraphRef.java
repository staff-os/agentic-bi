package io.staffos.semantic.graph;

import io.staffos.common.Hashing;

/** 业务键只在进程内解析，图服务只接收摘要。 */
public record GraphRef(String type, String key) implements Comparable<GraphRef> {
    public String id() {
        return Hashing.sha256(type + "|" + key);
    }

    public static GraphRef field(String dataset, String key) {
        return new GraphRef("field", dataset + "." + key);
    }

    @Override
    public int compareTo(GraphRef other) {
        int c = type.compareTo(other.type);
        return c != 0 ? c : key.compareTo(other.key);
    }
}
