package io.staffos.modeling;

import io.staffos.common.BiException;
import io.staffos.common.Scope;
import io.staffos.datasource.DataSourceService;
import io.staffos.datasource.TableMeta;
import io.staffos.semantic.model.SemanticModel;
import io.staffos.semantic.service.SemanticRepository;
import io.staffos.semantic.service.SemanticSearch;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 问题提到的字段不在指标所在的数据集，但在一张可以关联的表里时，推荐这条关联。
 *
 * <p>只给有建模权限的用户看，因为内容包含未发布的表和列名。采用仍走自动建模的抽样核对与发布检查。
 */
public final class RelationHints {
    private static final int MAX = 2;

    private final DataSourceService sources;
    private final DatasetStore store;
    private final SemanticRepository semantics;

    RelationHints(DataSourceService sources, DatasetStore store, SemanticRepository semantics) {
        this.sources = sources;
        this.store = store;
        this.semantics = semantics;
    }

    /**
     * 一条建议。
     *
     * @param dataset 指标所在数据集的名称
     * @param table 要关联的表，优先使用表注释
     * @param field 问题提到的字段
     */
    public record Hint(String dataset, String table, String field) {}

    List<Hint> find(Scope scope, List<String> datasets, String text) {
        if (!scope.isAdmin() && !scope.hasRole(Scope.DATA_STEWARD)) {
            return List.of();
        }
        SemanticModel model = semantics.current(scope);
        List<Hint> out = new ArrayList<>();
        for (String key : datasets) {
            DatasetRecord r = store.find(key).orElse(null);
            DatasetSpec spec = r == null ? null : r.published();
            if (r == null
                    || spec == null
                    || spec.base().customSql()
                    || !scope.tenant().equals(r.tenant()) && !"*".equals(r.tenant())
                    || !SemanticSearch.visible(model, spec.domain(), scope)) {
                continue;
            }
            try {
                var source = sources.get(scope.tenant(), spec.dataSource());
                var modeler = AutoModeler.open(scope, r, spec, source, sources, model, store);
                for (TableMeta t : modeler.unusedLookups()) {
                    String field = mentioned(t, spec, model, text);
                    if (!field.isEmpty() && out.size() < MAX) {
                        String remarks = t.remarks();
                        String label = remarks == null || remarks.isBlank() ? t.name() : remarks;
                        out.add(new Hint(spec.name(), label, field));
                    }
                }
            } catch (BiException e) {
                // 数据源不支持建模或暂不可用时没有建议。
                continue;
            }
        }
        return out;
    }

    /** 表里被问到、数据集又还没有的字段。敏感列不提示。 */
    private static String mentioned(
            TableMeta t, DatasetSpec spec, SemanticModel model, String text) {
        Set<String> known =
                spec.fields().stream()
                        .filter(f -> f.dimension() != null)
                        .map(f ->
                                model.dimension(f.dimension()).map(d -> d.name()).orElse(f.name()))
                        .collect(Collectors.toSet());
        for (var c : t.columns()) {
            if (c.primaryKey() || ModelConcepts.sensitive(c)) {
                continue;
            }
            String name = ColumnComment.of(c.remarks()).name();
            if (name.length() < 2 || known.contains(name)) {
                continue;
            }
            Set<String> words = new LinkedHashSet<>(List.of(name));
            words.addAll(FieldNames.synonyms(name));
            if (words.stream().anyMatch(text::contains)) {
                return name;
            }
        }
        return "";
    }

    /** 附在追问前面的说明；没有建议时为空。 */
    public static String text(List<Hint> hints) {
        return hints.stream()
                .map(h ->
                        "「"
                                + h.dataset()
                                + "」关联「"
                                + h.table()
                                + "」后可以使用「"
                                + h.field()
                                + "」，请在该数据集的自动建模中核对并采用。")
                .collect(Collectors.joining());
    }
}
