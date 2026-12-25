package io.staffos.app.config;

import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/** 独立开关只控制问数语义兜底，示例必须由部署方审核且不含真实问句或数据。 */
@ConfigurationProperties("bi.hint-vectors")
public record VectorHintSettings(
        boolean enabled,
        @DefaultValue("0.68") double minimum,
        @DefaultValue("0.025") double margin,
        List<Profile> profiles) {
    public record Profile(
            String tenant,
            String metric,
            String caliber,
            List<String> positive,
            List<String> negative) {
        public Profile {
            positive = List.copyOf(positive);
            negative = List.copyOf(negative);
            if (tenant.isBlank()
                    || metric.isBlank()
                    || caliber.isBlank()
                    || positive.isEmpty()
                    || negative.isEmpty()
                    || positive.size() + negative.size() > 16
                    || java.util.stream.Stream.concat(positive.stream(), negative.stream())
                            .anyMatch(s -> s.isBlank() || s.length() > 80)) {
                throw new IllegalArgumentException("请配置租户、指标、口径和不超过 16 个简短的正反例");
            }
        }
    }

    public VectorHintSettings {
        profiles = profiles == null ? List.of() : List.copyOf(profiles);
        if (!(minimum > 0 && minimum <= 1 && margin > 0 && margin <= 1) || profiles.size() > 256) {
            throw new IllegalArgumentException("向量召回阈值无效或示例配置过多");
        }
    }
}
