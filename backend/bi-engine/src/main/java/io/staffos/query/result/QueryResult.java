package io.staffos.query.result;

import io.staffos.query.compile.OutputColumn;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * Result envelope. The model only sees the preview and summary; the full result is stored and
 * referenced by {@code resultId}.
 *
 * @param status ok
 * @param columns column metadata
 * @param rows preview rows (detail rows only)
 * @param total the total row when rollup=total
 * @param rowCount detail rows in the full result
 * @param truncated the limit was reached; more rows may exist
 * @param resultId id of the stored full result
 * @param lineage provenance
 * @param warnings notes for the user
 * @param cached served from cache
 * @param sql the executed SQL (shown to users with SQL access only)
 * @param freshness how current each dataset behind the result is, at the time it is returned
 */
public record QueryResult(
        String status,
        List<OutputColumn> columns,
        List<Map<String, Object>> rows,
        @Nullable Map<String, Object> total,
        int rowCount,
        boolean truncated,
        String resultId,
        Lineage lineage,
        List<String> warnings,
        boolean cached,
        String sql,
        List<DataFreshness> freshness,
        @Nullable QueryQuality quality,
        @Nullable Instant executedAt) {

    public QueryResult {
        columns = List.copyOf(columns);
        rows = List.copyOf(rows);
        warnings = List.copyOf(warnings);
        freshness = freshness == null ? List.of() : List.copyOf(freshness);
    }

    /** A copy with the given freshness. */
    public QueryResult withFreshness(List<DataFreshness> current) {
        return new QueryResult(
                status,
                columns,
                rows,
                total,
                rowCount,
                truncated,
                resultId,
                lineage,
                warnings,
                cached,
                sql,
                current,
                quality,
                executedAt);
    }

    /** 只在返回前附加摘要，不能把某次检查固定到结果缓存。 */
    public QueryResult withQuality(@Nullable QueryQuality current) {
        return new QueryResult(
                status,
                columns,
                rows,
                total,
                rowCount,
                truncated,
                resultId,
                lineage,
                warnings,
                cached,
                sql,
                freshness,
                current,
                executedAt);
    }

    /** A copy marked as served from cache, whose full rows the caller reads under the given id. */
    public QueryResult asCached(String ownId) {
        return new QueryResult(
                status,
                columns,
                rows,
                total,
                rowCount,
                truncated,
                ownId,
                lineage,
                warnings,
                true,
                sql,
                freshness,
                quality,
                executedAt);
    }
}
