package io.staffos.governance.limits;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import java.time.Duration;
import java.util.Map;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * Tenant quotas, validated at startup.
 *
 * @param defaultRows rows when a query sets no limit
 * @param maxRows largest allowed limit
 * @param previewRows rows shown in chat and to the model
 * @param queryTimeout default statement timeout
 * @param maxQueryTimeout longest timeout a query may ask for
 * @param requestsPerMinute 每个用户在各请求类别中每分钟的默认额度
 * @param requestsByGroup 按类别覆盖默认额度，未配置时继承默认值
 * @param planParallelism nodes of one plan that may run at once
 */
@Validated
@ConfigurationProperties("bi.limits")
public record ResourceLimits(
        @Min(1) @Max(100_000) int defaultRows,
        @Min(1) @Max(1_000_000) int maxRows,
        @Min(1) @Max(500) int previewRows,
        @NotNull Duration queryTimeout,
        @NotNull Duration maxQueryTimeout,
        @Min(1) int requestsPerMinute,
        Map<RequestGroup, @NotNull @Min(1) Integer> requestsByGroup,
        @Min(1) @Max(64) int planParallelism) {
    public ResourceLimits {
        requestsByGroup = requestsByGroup == null ? Map.of() : Map.copyOf(requestsByGroup);
    }
}
