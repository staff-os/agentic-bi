package io.staffos.app.config;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * Platform settings.
 *
 * @param timezone business time zone for relative dates
 * @param fiscalStartMonth first month of the fiscal year
 * @param semanticModels semantic model YAML locations (Spring resource syntax)
 * @param demo demo warehouse settings
 * @param warehouses warehouse connection pools by data source key
 * @param llm model-based question parsing
 * @param analysis analysis thresholds
 * @param sharedEditor the one tenant whose stewards may change objects all tenants share (the
 *     deployed catalog); empty lets every tenant's stewards change them
 */
@Validated
@ConfigurationProperties("bi.platform")
public record PlatformProperties(
        @NotBlank String timezone,
        @Min(1) @Max(12) int fiscalStartMonth,
        List<String> semanticModels,
        @Valid Demo demo,
        Map<String, Warehouse> warehouses,
        @Valid Llm llm,
        @Valid Analysis analysis,
        @Nullable String sharedEditor) {

    /**
     * Demo mode: an in-memory H2 warehouse with generated data and the bundled model.
     *
     * @param enabled load the demo
     * @param anchor the day the demo data ends before; empty means today
     */
    public record Demo(boolean enabled, @Nullable LocalDate anchor) {}

    /**
     * A warehouse connection pool.
     *
     * @param url JDBC URL
     * @param username user
     * @param password password
     * @param maxPoolSize pool size
     */
    public record Warehouse(String url, String username, String password, int maxPoolSize) {}

    /** 可选模型解析配置，避免将密钥写入日志。 */
    public record Llm(
            boolean enabled, String baseUrl, String model, String apiKey, int timeoutSeconds) {
        @Override
        public String toString() {
            return "Llm[enabled=" + enabled + "]";
        }
    }

    /**
     * Thresholds for "significant change".
     *
     * @param ratioThreshold relative change for additive metrics (0.03 = 3%)
     * @param pointThreshold absolute change for ratio metrics (0.002 = 0.2 points)
     */
    public record Analysis(double ratioThreshold, double pointThreshold) {}
}
