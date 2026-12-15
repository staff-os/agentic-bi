---
name: data-intent-router
tier: meta
version: 1.0.0
description: 把用户的话分成问数、深度分析、报告三类，决定走快路径还是规划路径
triggers: []
tools: []
variables:
  analysis_keywords: [为什么, 原因, 归因, 怎么回事, 下滑, 下跌, 暴跌, 上涨, 异常, 波动, 诊断]
  report_keywords: [周报, 月报, 日报, 报告, 复盘]
---
# 意图路由

借鉴 QwenPaw 的 data-intent-router：先判断用户要的是什么，再决定执行路径。

1. 含报告类词语 → `report`，走场景技能（周报等），结果要经过审查后才能下发。
2. 含原因、归因类词语 → `analysis`，走规划路径：生成 DAG，用户确认后执行，结束前独立审查。
3. 其他 → `query`，走快路径：语义解析为 sq/1 查询，直接执行。

路由只看用户原话，不看历史回答，避免上一轮的结论把这一轮带偏。
