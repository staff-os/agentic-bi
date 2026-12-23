---
name: weekly-business-report
tier: scenario
version: 1.1.0
description: 经营日报、周报和月报：核心指标与对比期比较、主要变化的维度拆解、相关事件，审查通过后下发
triggers: [周报, 经营周报, 本周复盘, 日报, 月报]
tools: [metric_change, dimension_drilldown, event_recall, write_report]
variables:
  metrics: []
  dimensions: []
plan:
  - id: kpi
    title: 核心指标 ${item} 的${compare_label}
    tool: metric_change
    forEach: metrics
    params: {metric: "${item}", range: "${range}", compare: "${compare}"}
  - id: drill
    title: 按 ${item} 拆解 ${metric_name} 变化
    tool: dimension_drilldown
    dependsOn: [kpi]
    forEach: dimensions
    params: {metric: "${metric}", dimension: "${item}", range: "${range}", compare: "${compare}"}
  - id: events
    title: 召回同期业务事件
    tool: event_recall
    dependsOn: [kpi]
    params: {metric: "${metric}", range: "${range}"}
  - id: report
    title: 写出周报
    tool: write_report
    dependsOn: [drill, events]
    params: {metric: "${metric}", kind: weekly, title: "${title}"}
---
# 经营报告

| 周期 | 统计范围 | 对比 |
| --- | --- | --- |
| 日报 | 昨天 | 上周同一天 |
| 周报 | 上周 | 前一周 |
| 月报 | 上月 | 再上一个月 |

由调度中心按 cron 触发，默认是周报。审查未通过的报告不下发，进入人工复核队列。
