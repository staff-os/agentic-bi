---
name: metric-change
tier: atomic
version: 1.0.0
description: 确认指标在本期与对比期之间的变化幅度
triggers: [变化, 环比, 同比]
tools: [metric_change]
---
# 确认变化

先确认变化真实存在、幅度多大，再去找原因。变化不显著（幅度绝对值低于阈值）时直接告诉用户，不再下钻。
