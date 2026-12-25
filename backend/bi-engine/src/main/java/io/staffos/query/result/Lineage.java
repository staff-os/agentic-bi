package io.staffos.query.result;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.staffos.query.time.ResolvedTime;
import java.util.List;
import java.util.Objects;
import org.jspecify.annotations.Nullable;

/**
 * Where a result came from. The evidence panel and the review agent use it to check numbers.
 *
 * @param queryFingerprint hash of the normalized query with resolved dates and calibers
 * @param sqlHash hash of SQL and parameters
 * @param calibers caliber ids used
 * @param datasets dataset keys used
 * @param resolvedTime absolute dates
 * @param dataAsOf data version token at execution time
 * @param aclFingerprint hash of the permissions in force
 * @param modelVersion semantic model version
 * @param unverified true for SQL-gateway results that bypassed the semantic layer
 * @param metrics structured metric &amp; caliber traceability
 * @param fields structured field-level traceability (measures, filters, time, dimensions, row
 *     policies)
 * @param rowFilters human-readable row-level security predicates automatically injected
 * @param maskedFields display names of columns masked for the caller
 * @param sqlParams formatted bind parameters matching {@code ?} placeholders in SQL
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record Lineage(
        String queryFingerprint,
        String sqlHash,
        List<String> calibers,
        List<String> datasets,
        @Nullable ResolvedTime resolvedTime,
        String dataAsOf,
        String aclFingerprint,
        long modelVersion,
        boolean unverified,
        List<MetricTrace> metrics,
        List<FieldTrace> fields,
        List<String> rowFilters,
        List<String> maskedFields,
        List<String> sqlParams) {

    public Lineage {
        calibers = calibers == null ? List.of() : List.copyOf(calibers);
        datasets = datasets == null ? List.of() : List.copyOf(datasets);
        metrics = metrics == null ? List.of() : List.copyOf(metrics);
        fields = fields == null ? List.of() : List.copyOf(fields);
        rowFilters = rowFilters == null ? List.of() : List.copyOf(rowFilters);
        maskedFields = maskedFields == null ? List.of() : List.copyOf(maskedFields);
        sqlParams = sqlParams == null ? List.of() : List.copyOf(sqlParams);
    }

    /** Convenience constructor for SQL-gateway or minimal lineage without structured traces. */
    public Lineage(
            String queryFingerprint,
            String sqlHash,
            List<String> calibers,
            List<String> datasets,
            @Nullable ResolvedTime resolvedTime,
            String dataAsOf,
            String aclFingerprint,
            long modelVersion,
            boolean unverified) {
        this(
                queryFingerprint,
                sqlHash,
                calibers,
                datasets,
                resolvedTime,
                dataAsOf,
                aclFingerprint,
                modelVersion,
                unverified,
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                List.of());
    }

    /** 移除参数、物理表列、关联条件和技术公式。 */
    public Lineage withoutSqlParams() {
        return new Lineage(
                queryFingerprint,
                sqlHash,
                calibers,
                datasets,
                resolvedTime,
                dataAsOf,
                aclFingerprint,
                modelVersion,
                unverified,
                metrics.stream().map(MetricTrace::business).toList(),
                fields.stream().map(FieldTrace::business).toList(),
                rowFilters,
                maskedFields,
                List.of());
    }

    /**
     * Trace of one metric caliber participating in a query.
     *
     * @param key metric key
     * @param name metric display name
     * @param caliberId caliber version id, e.g. {@code gmv@v2}
     * @param version caliber version number
     * @param source how the caliber was chosen: {@code DEFAULT}, {@code PERSONAL} or {@code EXPLICIT}
     * @param role {@code PRIMARY} for queried metrics, {@code COMPONENT} for hidden inputs of
     *     composite metrics
     * @param dataset dataset key (empty for composite metrics)
     * @param datasetName dataset display name (empty for composite metrics)
     * @param table physical base table (empty for composite metrics)
     * @param summary plain-language caliber definition
     * @param formula concise formula expression, e.g. {@code SUM(pay_amount)} or {@code gmv /
     *     order_cnt}
     * @param timeField display name of the time field used (empty for composite metrics)
     * @param additivity roll-up rule ({@code ADDITIVE}, {@code SEMI_ADDITIVE}, {@code NON_ADDITIVE})
     * @param approver who approved this caliber version, if known
     * @param inputs component metric keys for composite metrics
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record MetricTrace(
            String key,
            String name,
            String caliberId,
            int version,
            String source,
            String role,
            String dataset,
            String datasetName,
            String table,
            String summary,
            @Nullable String formula,
            String timeField,
            String additivity,
            @Nullable String approver,
            List<String> inputs) {
        public MetricTrace {
            inputs = inputs == null ? List.of() : List.copyOf(inputs);
        }

        public MetricTrace business() {
            return new MetricTrace(
                    key,
                    name,
                    caliberId,
                    version,
                    source,
                    role,
                    dataset,
                    datasetName,
                    "",
                    summary,
                    null,
                    timeField,
                    additivity,
                    approver,
                    inputs);
        }
    }

    /** 计算字段的直接输入，父键和字段键都属于同一个数据集。 */
    public record FieldInput(
            String parent,
            String key,
            String name,
            String table,
            String column,
            @Nullable String joinInfo,
            boolean calculated) {
        FieldInput business() {
            return new FieldInput(parent, key, name, "", "", null, calculated);
        }
    }

    /**
     * Trace of one dataset field touched by a compiled query.
     *
     * @param role semantic role: {@code METRIC}, {@code CALIBER_FILTER}, {@code TIME}, {@code
     *     DIMENSION}, {@code QUERY_FILTER}, or {@code ROW_POLICY}
     * @param dataset dataset key
     * @param datasetName dataset display name
     * @param fieldKey dataset field key
     * @param fieldName human-readable field or dimension name
     * @param table physical table name resolved from base table or joined lookup table
     * @param column physical column name (or full expression for calculated fields)
     * @param calculated true when the field is a calculated expression rather than a single column
     * @param joinInfo SQL join clause when the field comes from a joined lookup table
     * @param rule aggregation, filter predicate, time window, or policy rule applied to this field
     * @param masked true when values in this column are masked for the caller
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record FieldTrace(
            String role,
            String dataset,
            String datasetName,
            String fieldKey,
            String fieldName,
            String table,
            String column,
            boolean calculated,
            @Nullable String joinInfo,
            String rule,
            boolean masked,
            List<String> metricKeys,
            @Nullable String operation,
            List<FieldInput> inputs) {
        public FieldTrace {
            metricKeys = metricKeys == null ? List.of() : List.copyOf(metricKeys);
            inputs = inputs == null ? List.of() : List.copyOf(inputs);
        }

        public FieldTrace business() {
            return new FieldTrace(
                    role,
                    dataset,
                    datasetName,
                    fieldKey,
                    fieldName,
                    "",
                    "",
                    calculated,
                    null,
                    "METRIC".equals(role) ? Objects.requireNonNullElse(operation, "指标度量") : rule,
                    masked,
                    metricKeys,
                    operation,
                    inputs.stream().map(FieldInput::business).toList());
        }
    }
}
