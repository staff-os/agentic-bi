---
name: event-recall
tier: atomic
version: 1.0.0
description: 召回与时间、指标、维度取值重叠的业务事件，作为原因候选
triggers: [事件, 活动, 故障]
tools: [event_recall]
---
# 事件召回

只召回时间重叠且指标相关的事件。事件是原因候选，不是结论：要与下钻结果相互印证。
