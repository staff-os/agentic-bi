package io.staffos.modeling;

import io.staffos.common.Hashing;
import io.staffos.datasource.DataSourceRecord;
import io.staffos.datasource.TableMeta;
import io.staffos.datasource.jdbc.KeyMetadata;
import io.staffos.modeling.DatasetSpec.KeyPair;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import tools.jackson.databind.json.JsonMapper;

/** 目录指纹可在只读影响分析时重算；实时指纹另由发布环节按驱动返回的有序键组核验。 */
final class RelationStamp {
    static final String DECLARED = "fk:";
    private static final String VERSION = DECLARED + "v2:";
    private static final String STRUCTURAL = "struct:v2:";
    private static final JsonMapper JSON = JsonMapper.builder().build();

    private RelationStamp() {}

    private record Binding(
            String tenant,
            String source,
            String createdAt,
            long revision,
            String sync,
            TableMeta fact,
            TableMeta target,
            List<KeyPair> pairs) {}

    private static String catalog(
            DataSourceRecord source, TableMeta base, TableMeta target, List<KeyPair> pairs) {
        var shape =
                new Binding(
                        source.tenant(),
                        source.key(),
                        source.createdAt().toString(),
                        source.version(),
                        Objects.toString(source.lastSync(), ""),
                        base,
                        target,
                        pairs);
        return Hashing.sha256(JSON.writeValueAsString(shape));
    }

    static String issue(
            DataSourceRecord source,
            TableMeta base,
            KeyMetadata from,
            TableMeta target,
            KeyMetadata to,
            List<KeyPair> pairs,
            boolean soleDeclaration) {
        String directory = catalog(source, base, target, pairs);
        String kind = soleDeclaration ? VERSION : STRUCTURAL;
        String live = Hashing.sha256(JSON.writeValueAsString(List.of(kind, directory, from, to)));
        return kind + directory + "." + live;
    }

    /** 本地快照只能排除已失效路径，不能代替发布时的重新验键。 */
    static boolean current(
            @Nullable String proof,
            DataSourceRecord source,
            TableMeta base,
            TableMeta target,
            List<KeyPair> pairs) {
        if (proof == null || !proof.startsWith(VERSION) && !proof.startsWith(STRUCTURAL)) {
            return false;
        }
        String prefix =
                (proof.startsWith(VERSION) ? VERSION : STRUCTURAL)
                        + catalog(source, base, target, pairs)
                        + ".";
        return proof.startsWith(prefix) && proof.substring(prefix.length()).matches("[0-9a-f]{64}");
    }

    static boolean matches(
            String proof,
            DataSourceRecord source,
            TableMeta base,
            KeyMetadata from,
            TableMeta target,
            KeyMetadata to,
            List<KeyPair> pairs,
            boolean declared) {
        if (proof.startsWith(VERSION) || proof.startsWith(STRUCTURAL)) {
            return proof.equals(issue(source, base, from, target, to, pairs, declared));
        }
        String expected = legacy(source, base, from, target, to, pairs);
        return proof.equals(declared ? DECLARED + expected : expected);
    }

    private static String legacy(
            DataSourceRecord source,
            TableMeta base,
            KeyMetadata from,
            TableMeta target,
            KeyMetadata to,
            List<KeyPair> pairs) {
        return Hashing.sha256(
                List.of(source.key(), source.version(), base, from, target, to, pairs).toString());
    }

    /** 物理列序不是主键声明序。仅检查覆盖与唯一性，实际声明顺序和配对关系由指纹完整保留。 */
    static boolean complete(TableMeta table, List<String> names) {
        var catalog =
                table.columns().stream()
                        .filter(TableMeta.Column::primaryKey)
                        .map(c -> c.name().toLowerCase(Locale.ROOT))
                        .sorted()
                        .toList();
        var actual = names.stream().map(s -> s.toLowerCase(Locale.ROOT)).sorted().toList();
        return !catalog.isEmpty()
                && actual.equals(catalog)
                && actual.stream().distinct().count() == actual.size();
    }
}
