package io.staffos.modeling;

import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.datasource.DataSourceRecord;
import io.staffos.datasource.DataSourceService;
import io.staffos.datasource.DataSourceType;
import io.staffos.datasource.TableMeta;
import io.staffos.modeling.DatasetSpec.JoinSpec;
import io.staffos.modeling.DatasetSpec.KeyPair;
import io.staffos.modeling.ModelingService.JoinSuggestion;
import io.staffos.semantic.model.Enums.Cardinality;
import io.staffos.semantic.model.Enums.JoinType;
import io.staffos.semantic.model.SemanticModel;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** 为草稿生成一条关联和关联表的字段。 */
final class JoinDrafts {
    private JoinDrafts() {}

    /**
     * @param given 关联列，按不区分大小写的列名对应到已同步的列；为空时自动推荐
     */
    static JoinSuggestion suggest(
            DataSourceService dataSources,
            DataSourceRecord source,
            SemanticModel model,
            String tenant,
            DatasetSpec draft,
            String table,
            JoinType joinType,
            List<KeyPair> given) {
        DataSourceType type = SqlDatasets.modelable(source);
        TableMeta base = SqlDatasets.baseMeta(dataSources, tenant, source, draft);
        TableMeta lookup = SqlDatasets.synced(dataSources, tenant, source, table);
        if (!SpecValidator.safeTable(lookup.name(), type)) {
            throw invalid("table", "表名 " + lookup.name() + " 含有平台暂不支持的字符或大小写");
        }
        List<KeyPair> keys =
                given.isEmpty()
                        ? FieldInference.suggestKeys(base, lookup)
                        : given.stream()
                                .map(k ->
                                        new KeyPair(
                                                column(base, k.baseColumn()),
                                                column(lookup, k.lookupColumn())))
                                .toList();
        String alias = FieldInference.alias(lookup.name(), new HashSet<>(draft.aliases()));
        Set<String> lookupKeys = new HashSet<>();
        keys.forEach(k -> lookupKeys.add(k.lookupColumn()));
        Set<String> taken = new HashSet<>();
        draft.fields().forEach(f -> taken.add(f.key()));
        FieldInference.Result inferred =
                FieldInference.infer(
                        lookup,
                        type,
                        alias,
                        lookupKeys,
                        taken,
                        model,
                        draft.dimensions(),
                        draft.key(),
                        new FieldInference.Lookup("", "", source.key(), draft.domain(), true));
        JoinSpec join = new JoinSpec(lookup.name(), alias, joinType, Cardinality.MANY_TO_ONE, keys);
        return new JoinSuggestion(
                join, inferred.fields(), inferred.dimensions(), inferred.skipped());
    }

    private static String column(TableMeta table, String name) {
        return table.columns().stream()
                .map(TableMeta.Column::name)
                .filter(name::equalsIgnoreCase)
                .findFirst()
                .orElseThrow(() -> invalid("keys", "表 " + table.name() + " 中没有列 " + name));
    }

    private static BiException invalid(String field, String message) {
        return new BiException(ErrorCode.INVALID_REQUEST, message, Map.of("field", field));
    }
}
