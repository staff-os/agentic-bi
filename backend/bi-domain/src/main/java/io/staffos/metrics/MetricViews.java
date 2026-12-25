package io.staffos.metrics;

import java.time.Instant;
import java.util.List;
import org.jspecify.annotations.Nullable;

/** What the metric pages show. */
public final class MetricViews {
    private MetricViews() {}

    /**
     * One row of the catalog.
     *
     * @param key metric key
     * @param name name
     * @param synonyms synonyms
     * @param description description
     * @param domain domain key
     * @param domainName domain name
     * @param type atomic or composite
     * @param unit unit
     * @param format format
     * @param currentCaliber current caliber id; null for a new composite under review
     * @param definition the current caliber in plain words
     * @param pending draft or review when a change is open
     * @param pendingNew true for a composite metric whose first version is not yet approved
     */
    public record MetricEntry(
            String key,
            String name,
            List<String> synonyms,
            String description,
            String domain,
            String domainName,
            String type,
            String unit,
            String format,
            @Nullable String currentCaliber,
            String definition,
            @Nullable String pending,
            boolean pendingNew,
            boolean offline) {}

    /**
     * A metric's detail page.
     *
     * @param key metric key
     * @param name name
     * @param synonyms synonyms
     * @param description description
     * @param domainName domain name
     * @param type atomic or composite
     * @param unit unit
     * @param format format
     * @param owner responsible person
     * @param current the current version, null for a new composite under review
     * @param lineage where the numbers come from
     * @param versions every version, oldest first
     * @param uses dashboards, subscriptions and alerts using it that the viewer may see
     * @param composites composite metrics computed from it
     * @param verifiedQuestions verified questions that use it
     * @param actions what the viewer may do
     * @param editor choices for editing, for data stewards
     */
    public record MetricDetail(
            String key,
            String name,
            List<String> synonyms,
            String description,
            String domainName,
            String type,
            String unit,
            String format,
            String owner,
            boolean offline,
            @Nullable CaliberVersion current,
            MetricLineage lineage,
            List<CaliberVersion> versions,
            List<MetricUse> uses,
            List<KeyName> composites,
            List<String> verifiedQuestions,
            MetricActions actions,
            @Nullable CaliberEditor editor) {}

    /**
     * One version of a metric's caliber.
     *
     * @param caliberId {@code metric@vN}
     * @param version version number
     * @param status current, active (an earlier version still usable), retired, draft or review
     * @param definition how it computes
     * @param text the definition in plain words
     * @param diff what changed from the version it replaces
     * @param reason why
     * @param proposedBy who proposed it
     * @param proposedAt when
     * @param submittedAt when submitted for review
     * @param reviewedBy who approved or rejected it
     * @param reviewedAt when
     * @param comment reviewer's comment
     * @param replay the test run saved at submission
     * @param applies 这个版本适用的业务日期，例如「2026-06-01 起」；已回滚或被取代的版本为「不再适用」
     */
    public record CaliberVersion(
            String caliberId,
            int version,
            String status,
            Definition definition,
            String text,
            List<String> diff,
            String reason,
            @Nullable String proposedBy,
            @Nullable Instant proposedAt,
            @Nullable Instant submittedAt,
            @Nullable String reviewedBy,
            @Nullable Instant reviewedAt,
            @Nullable String comment,
            @Nullable Replay replay,
            String applies) {}

    /**
     * Where a metric's numbers come from.
     *
     * @param dataset dataset key, empty for a composite
     * @param datasetName dataset name
     * @param dataSource data source key
     * @param table base table
     * @param fields fields the caliber reads, as {@code 名称（列）}
     * @param inputs for a composite, the metrics it is computed from
     */
    public record MetricLineage(
            String dataset,
            String datasetName,
            String dataSource,
            String table,
            List<String> fields,
            List<KeyName> inputs) {}

    /**
     * A key and its name.
     *
     * @param key key
     * @param name name
     */
    public record KeyName(String key, String name) {}

    /**
     * An asset that uses the metric.
     *
     * @param kind dashboard, subscription or alert
     * @param id asset id
     * @param title name
     * @param owner creator
     * @param via the composite metric it uses this metric through, if any
     */
    public record MetricUse(
            String kind, String id, String title, String owner, @Nullable String via) {}

    /**
     * What the viewer may do.
     *
     * @param edit start or edit a change (data stewards)
     * @param review approve or reject the version under review
     * @param rollback go back to the previous version
     * @param note why an action is unavailable, e.g. 等待其他数据管理员评审
     */
    public record MetricActions(
            boolean edit, boolean review, boolean rollback, @Nullable String note) {}

    /**
     * Choices for the caliber editor.
     *
     * @param fields fields of the metric's dataset
     * @param dimensions dimensions last week can be split by in a test run
     * @param metrics atomic metrics a composite may use
     */
    public record CaliberEditor(
            List<EditorField> fields, List<KeyName> dimensions, List<KeyName> metrics) {}

    /**
     * A dataset field.
     *
     * @param key field key
     * @param name display name
     * @param semanticType measure, dimension, time or identifier
     * @param dataType data type
     * @param values known values of its dimension, for filter completion
     */
    public record EditorField(
            String key, String name, String semanticType, String dataType, List<String> values) {}

    /**
     * A dataset available when creating an atomic metric from metric management.
     *
     * @param key dataset key
     * @param name dataset name
     * @param domain domain key
     * @param domainName domain name
     * @param dataSource data source key
     * @param baseTable base table name
     * @param defaultTimeField default time field key on this dataset, empty if none
     * @param fields fields of the dataset
     * @param dimensions dimensions available for breakdown during test runs
     */
    public record AtomicDatasetOption(
            String key,
            String name,
            String domain,
            String domainName,
            String dataSource,
            String baseTable,
            String defaultTimeField,
            List<EditorField> fields,
            List<KeyName> dimensions) {}

    /**
     * A version waiting for review.
     *
     * @param metric metric key
     * @param metricName metric name
     * @param caliberId version id
     * @param version version number
     * @param proposedBy who submitted it
     * @param submittedAt when
     * @param reason why
     * @param diff what changes
     * @param maxChange largest weekly change in the test run
     * @param newMetric true for a new metric created in metric management
     */
    public record CaliberReview(
            String metric,
            String metricName,
            String caliberId,
            int version,
            String proposedBy,
            @Nullable Instant submittedAt,
            String reason,
            List<String> diff,
            @Nullable Double maxChange,
            boolean newMetric) {}
}
