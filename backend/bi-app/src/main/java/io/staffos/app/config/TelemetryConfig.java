package io.staffos.app.config;

import io.micrometer.core.instrument.Meter;
import io.micrometer.core.instrument.config.MeterFilter;
import java.util.Set;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** 观测数据离开进程之前，限制业务标签并禁用可能暴露模型名、目标主机和实际路径的自动采集。 */
@Configuration(proxyBeanMethods = false)
class TelemetryConfig {
    private static final Set<String> BI_TAGS =
            Set.of(
                    "application",
                    "mode",
                    "status",
                    "changed",
                    "result",
                    "check",
                    "reason",
                    "outcome",
                    "entry",
                    "stage",
                    "error",
                    "path",
                    "kind",
                    "route",
                    "cache",
                    "type",
                    "operation",
                    "state",
                    "delivery");

    @Bean
    MeterFilter safeBusinessTags() {
        return new MeterFilter() {
            @Override
            public Meter.Id map(Meter.Id id) {
                // 磁盘指标默认包含进程的完整工作目录。
                if (id.getName().startsWith("disk.")) {
                    return id.replaceTags(
                            id.getTags().stream()
                                    .filter(tag -> !"path".equals(tag.getKey()))
                                    .toList());
                }
                if (!id.getName().startsWith("bi.")) {
                    return id;
                }
                return id.replaceTags(
                        id.getTags().stream()
                                .filter(tag -> BI_TAGS.contains(tag.getKey()))
                                .toList());
            }
        };
    }

    @Bean
    MeterFilter skipRemoteEndpoints() {
        return MeterFilter.deny(id -> {
            String name = id.getName();
            String pool = id.getTag("pool");
            // 业务连接池名称含物理数据源标识，不向应用级采集器暴露。
            return (pool != null && (pool.startsWith("ds-") || pool.startsWith("warehouse-")))
                    || name.startsWith("http.client.")
                    || name.startsWith("spring.ai.")
                    || name.startsWith("gen_ai.")
                    || name.startsWith("gen.ai.");
        });
    }
}
