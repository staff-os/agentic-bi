package io.staffos.app.intelligence;

import io.staffos.common.Hashing;
import io.staffos.datasource.DataSourceRecord;
import io.staffos.modeling.DatasetSpec;
import io.staffos.semantic.model.Dataset;
import java.util.List;

/** 画像必须对应同一来源修订、同步批次和可见主表字段。重绑维度或改变密级须重新采集。 */
final class ProfileBinding {
    private ProfileBinding() {}

    static String of(DataSourceRecord source, DatasetSpec spec) {
        var fields =
                spec.fields().stream()
                        .filter(f ->
                                !f.hidden()
                                        && !f.calculated()
                                        && spec.base().alias().equals(f.alias()))
                        .map(f ->
                                List.of(
                                                f.key(),
                                                f.column(),
                                                f.sensitivity(),
                                                String.valueOf(f.dimension()))
                                        .toString())
                        .sorted()
                        .toList();
        return digest(source, spec.key(), spec.domain(), spec.base().table(), fields);
    }

    static String of(DataSourceRecord source, Dataset ds) {
        String prefix = ds.baseAlias() + ".";
        var fields =
                ds.fields().stream()
                        .filter(f -> !f.calculated() && f.expr().startsWith(prefix))
                        .map(f ->
                                List.of(
                                                f.key(),
                                                f.expr().substring(prefix.length()),
                                                f.sensitivity(),
                                                String.valueOf(f.dimension()))
                                        .toString())
                        .sorted()
                        .toList();
        return digest(source, ds.key(), ds.domain(), ds.baseTable(), fields);
    }

    private static String digest(
            DataSourceRecord source,
            String dataset,
            String domain,
            String table,
            List<String> fields) {
        return Hashing.sha256(
                List.of(
                                source.key(),
                                source.createdAt(),
                                source.version(),
                                String.valueOf(source.lastSync()),
                                dataset,
                                domain,
                                table,
                                fields)
                        .toString());
    }
}
