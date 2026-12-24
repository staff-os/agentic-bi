package io.staffos.app.config;

import io.staffos.agent.DatasetChoices.Mode;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/** 自动选数据集的部署默认模式。租户管理员切换之后以租户的设置为准。 */
@ConfigurationProperties("bi.dataset-choice")
public record DatasetChoiceSettings(@DefaultValue("SHADOW") Mode mode) {}
