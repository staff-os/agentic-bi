package io.staffos.app.config;

import io.staffos.agent.AttributionGraph;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/** 图谱辅助归因的开关，与影响分析的 Neo4j 模式无关。影子模式只统计计划会增加哪些步骤，不修改计划和报告。 */
@ConfigurationProperties("bi.graph-attribution")
public record GraphAttributionSettings(@DefaultValue("SHADOW") AttributionGraph.Mode mode) {}
