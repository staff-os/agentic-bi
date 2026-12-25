package io.staffos.app.config;

import io.staffos.agent.Reviews;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/** 审查是否核对归因逻辑。影子模式只统计，不改变问数和周期报告的审查结果。告警的自动分析始终核对。 */
@ConfigurationProperties("bi.review")
public record ReviewSettings(@DefaultValue("SHADOW") Reviews.Mode structure) {}
