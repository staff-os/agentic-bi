---
name: dimension-drilldown
tier: atomic
version: 1.0.0
description: 按一个维度拆解指标变化，计算各取值的贡献度
triggers: [拆解, 下钻, 贡献]
tools: [dimension_drilldown]
---
# 维度下钻

贡献度 = 该取值的变化量 / 总变化量。可加指标直接相减；比率类指标给出各取值的差值，不计算贡献度。

每个维度读取全部取值。超过 200 个时不判断哪个取值变化最大。
