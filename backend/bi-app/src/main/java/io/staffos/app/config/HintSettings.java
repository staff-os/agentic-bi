package io.staffos.app.config;

import io.staffos.semantic.model.Hint;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/** 随部署加载的有限词表。影子模式只统计差异，不修改对话。 */
@ConfigurationProperties("bi.hints")
public record HintSettings(@DefaultValue("SHADOW") Mode mode, List<Hint> entries) {
    public enum Mode {
        OFF,
        SHADOW,
        ACTIVE
    }

    public HintSettings {
        entries = entries == null ? List.of() : List.copyOf(entries);
        if (entries.size() > 256) {
            throw new IllegalArgumentException("业务词义配置最多 256 条");
        }
    }
}
