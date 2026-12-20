---
name: weekly-business-report
tier: scenario
version: 1.0.0
description: 经营周报：核心指标环比、主要变化的维度拆解、相关事件，审查通过后下发
triggers: [周报, 经营周报, 本周复盘]
tools: [metric_change, dimension_drilldown, event_recall, write_report]
variables:
  metrics: []
  dimensions: []
plan:
  - id: kpi
    title: 核心指标 ${item} 上周环比
    tool: metric_change
    forEach: metrics
    params: {metric: "${item}", range: last_week, compare: wow}
  - id: drill
    title: 按 ${item} 拆解 ${metric_name} 变化
    tool: dimension_drilldown
    dependsOn: [kpi]
    forEach: dimensions
    params: {metric: "${metric}", dimension: "${item}", range: last_week, compare: wow}
  - id: events
    title: 召回上周业务事件
    tool: event_recall
    dependsOn: [kpi]
    params: {metric: "${metric}", range: last_week}
  - id: report
    title: 写出周报
    tool: write_report
    dependsOn: [drill, events]
    params: {metric: "${metric}", kind: weekly, title: "${title}"}
---
# 经营周报

周报由调度中心按 cron 触发。审查未通过的周报不下发，进入人工复核队列。
