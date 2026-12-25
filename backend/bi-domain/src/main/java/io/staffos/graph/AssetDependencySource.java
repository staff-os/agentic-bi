package io.staffos.graph;

import io.staffos.query.protocol.SemanticQuery;
import io.staffos.semantic.graph.GraphRef;
import java.util.List;
import org.jspecify.annotations.Nullable;

/** 按租户读取资产，不包含任何收件人信息。 */
public interface AssetDependencySource {
    List<Asset> load(String tenant);

    record Asset(
            GraphRef ref,
            String title,
            String owner,
            boolean shared,
            String revision,
            List<Binding> bindings,
            @Nullable String board,
            List<String> selected) {
        public Asset {
            bindings = List.copyOf(bindings);
            selected = List.copyOf(selected);
        }
    }

    record Binding(String id, String label, SemanticQuery query, List<String> filters) {
        public Binding {
            filters = List.copyOf(filters);
        }

        public Binding(SemanticQuery query) {
            this("", "", query, List.of());
        }
    }
}
