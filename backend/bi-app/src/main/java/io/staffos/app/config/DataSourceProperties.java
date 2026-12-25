package io.staffos.app.config;

import java.util.List;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Data source connections ({@code bi.datasource}).
 *
 * @param secretKey Base64 AES-256 key that encrypts stored passwords; required
 * @param allowEmbedded offer the H2 in-memory type (development and tests only)
 * @param blockedHosts host names and addresses the platform never connects to
 * @param blockLinkLocal refuse link-local addresses such as cloud metadata endpoints
 * @param blockLoopback refuse loopback and unspecified addresses (localhost, 127.0.0.0/8, ::1)
 * @param maxTables most tables one metadata sync reads
 * @param previewRows rows a table preview shows
 */
@ConfigurationProperties("bi.datasource")
public record DataSourceProperties(
        @Nullable String secretKey,
        boolean allowEmbedded,
        @Nullable List<String> blockedHosts,
        @Nullable Boolean blockLinkLocal,
        @Nullable Boolean blockLoopback,
        int maxTables,
        int previewRows) {}
