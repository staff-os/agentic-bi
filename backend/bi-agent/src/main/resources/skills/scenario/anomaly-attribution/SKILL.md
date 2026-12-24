---
name: anomaly-attribution
tier: scenario
version: 1.2.0
description: 指标异动归因：确认变化、检查指标构成、逐维度下钻定位、在贡献最大的取值内逐层拆解、召回业务事件、写出有证据的结论
triggers: [为什么, 原因, 归因, 怎么回事, 下滑, 下跌, 暴跌, 异常]
tools: [metric_change, metric_parts, dimension_drilldown, layered_drilldown, event_recall, write_report]
requiresConfirmation: false
variables:
  dimensions: []
  composed: []
  layered: []
  related_metrics: []
plan:
  - id: confirm
    title: 确认 ${metric_name} 的${compare_label}变化
    tool: metric_change
    params: {metric: "${metric}", range: "${range}", n: "${n}", start: "${start}", end: "${end}", compare: "${compare}", halt_if_flat: true}
  - id: parts
    title: 检查 ${metric_name} 的构成变化
    tool: metric_parts
    dependsOn: [confirm]
    forEach: composed
    params: {metric: "${metric}", range: "${range}", n: "${n}", start: "${start}", end: "${end}", compare: "${compare}"}
  - id: drill
    title: 按 ${item} 拆解 ${metric_name} 的变化
    tool: dimension_drilldown
    dependsOn: [confirm]
    forEach: dimensions
    params: {metric: "${metric}", dimension: "${item}", range: "${range}", n: "${n}", start: "${start}", end: "${end}", compare: "${compare}"}
  - id: path
    title: 在贡献最大的取值内逐层定位
    tool: layered_drilldown
    dependsOn: [drill]
    forEach: layered
    params: {metric: "${metric}", range: "${range}", n: "${n}", start: "${start}", end: "${end}", compare: "${compare}"}
  - id: events
    title: 召回同期相关业务事件
    tool: event_recall
    dependsOn: [confirm]
    params: {metric: "${metric}", range: "${range}", n: "${n}", start: "${start}", end: "${end}", related: "${related_metrics}"}
  - id: report
    title: 汇总证据，写出归因结论
    tool: write_report
    dependsOn: [parts, drill, path, events]
    params: {metric: "${metric}", kind: attribution}
---
# 异动归因

1. **确认变化**：变化不显著就停在这一步，告诉用户"没有明显异动"。
2. **检查构成**：比率看分子和分母，复合指标看各组成指标，说明变化来自哪一项。这是算术关系，不是业务原因。
3. **逐维度下钻**：每个维度一个节点，可并行；找出贡献度最大的取值。同期事件涉及的维度会补进计划。
4. **逐层定位**：可加指标在贡献最大的取值内继续拆下一层，最多三层。每层重新判断变化是否显著，没有明显集中就停止。
5. **事件召回**：时间、指标相关的事件才作为原因候选。只涉及组成指标的事件写成待验证线索。
6. **写结论**：每个数字都引用证据；事件与下钻结果互相印证时才写"主要原因"，否则写"可能原因"。

问数自动执行并展示进度。用户可中途停止，结束后可调整拆解维度并重新分析。外部工具只请求计划时保留确认。
