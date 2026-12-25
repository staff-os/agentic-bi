package io.staffos.datasource;

import java.time.Instant;
import org.jspecify.annotations.Nullable;

/**
 * A stored data source.
 *
 * @param key identifier used by datasets and queries; immutable
 * @param tenant owning tenant; {@code *} for built-in sources shared by all tenants
 * @param name display name
 * @param description what the data is, for people browsing sources
 * @param type connector type
 * @param settings connection settings without the password
 * @param secret encrypted password; empty for built-in sources
 * @param builtIn configured by the deployment, read-only in the UI
 * @param status result of the latest connection test
 * @param lastTest the latest connection test
 * @param lastSync the latest metadata sync
 * @param createdBy who created it
 * @param createdAt when
 * @param updatedBy who changed it last
 * @param updatedAt when
 * @param version optimistic-lock version, bumped on every change of the definition
 */
public record DataSourceRecord(
        String key,
        String tenant,
        String name,
        @Nullable String description,
        DataSourceType type,
        ConnectionSettings settings,
        @Nullable String secret,
        boolean builtIn,
        Status status,
        @Nullable TestResult lastTest,
        @Nullable SyncSummary lastSync,
        String createdBy,
        Instant createdAt,
        String updatedBy,
        Instant updatedAt,
        long version) {

    /** Tenant marker of sources every tenant sees. */
    public static final String ALL_TENANTS = "*";

    /** Connection state shown in lists. */
    public enum Status {
        UNTESTED,
        OK,
        FAILED
    }

    /** Where the source lives, for lists and detail pages. */
    public String address() {
        if (type == DataSourceType.FILE) {
            return "文件快照";
        }
        return builtIn ? "部署配置 · " + key : settings.address(type);
    }

    public DataSourceRecord withTest(TestResult r) {
        return new DataSourceRecord(
                key,
                tenant,
                name,
                description,
                type,
                settings,
                secret,
                builtIn,
                r.ok() ? Status.OK : Status.FAILED,
                r,
                lastSync,
                createdBy,
                createdAt,
                updatedBy,
                updatedAt,
                version);
    }

    public DataSourceRecord withSync(SyncSummary s) {
        return new DataSourceRecord(
                key,
                tenant,
                name,
                description,
                type,
                settings,
                secret,
                builtIn,
                status,
                lastTest,
                s,
                createdBy,
                createdAt,
                updatedBy,
                updatedAt,
                version);
    }
}
