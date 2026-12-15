---
name: trend-diagnosis
tier: composite
version: 1.0.0
description: 看指标近几周趋势并确认最新一期的变化
triggers: [趋势, 走势]
tools: [semantic_query, metric_change]
variables:
  weeks: 6
plan:
  - id: trend
    title: 查看 ${metric} 近 ${weeks} 周趋势
    tool: semantic_query
    params: {metric: "${metric}", grain: week, range: last_n_weeks, n: "${weeks}"}
  - id: change
    title: 确认 ${metric} 最近一周的环比变化
    tool: metric_change
    dependsOn: [trend]
    params: {metric: "${metric}", range: last_week, compare: wow}
---
# 趋势诊断

先看趋势判断是否偶发，再看最近一期的变化。
