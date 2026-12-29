package io.staffos.app.config;

import io.staffos.query.compile.QueryPeriods;
import java.util.Map;
import org.springframework.boot.context.properties.ConfigurationProperties;

/** 精确按租户、指标标识登记默认周期，部署时未知的枚举值阻止启动。 */
@ConfigurationProperties("bi.query")
public record QueryPeriodProperties(
        Map<String, Map<String, QueryPeriods.Period>> periods, Map<String, Integer> recentDays) {
    public QueryPeriods rules() {
        return new QueryPeriods(
                periods == null ? Map.of() : periods, recentDays == null ? Map.of() : recentDays);
    }
}
