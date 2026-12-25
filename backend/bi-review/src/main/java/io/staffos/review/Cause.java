package io.staffos.review;

/**
 * 报告把哪个事件写成了主要原因。
 *
 * @param claim 结论的序号
 * @param metric 变化的指标
 * @param evidenceId 事件所在的证据表
 * @param eventId 事件编号
 */
public record Cause(int claim, String metric, String evidenceId, String eventId) {}
