package io.staffos.app.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/** 图谱辅助问数的开关，与影响分析的 Neo4j 模式无关。影子模式只统计差异，不修改对话。 */
@ConfigurationProperties("bi.graph-assist")
public record GraphAssistSettings(@DefaultValue("SHADOW") Mode mode) {
    public enum Mode {
        OFF,
        SHADOW,
        ACTIVE
    }
}
