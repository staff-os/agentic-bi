package io.staffos.agent.nlq;

/** 限定数据集的问题没有回答的原因。用于评测归类和运行统计，不返回给客户端。 */
public enum Unclear {
    TIME_OR_RANK("时间、排名或对比"),
    SEVERAL("多个返回对象"),
    VALUE("实体或字段未识别"),
    UNPUBLISHED("口径未发布"),
    NESTED("条件嵌套或不完整"),
    MODEL("模型未能给出可核对的结果"),
    AGGREGATION("统计方式或计数对象不明确");

    private final String label;

    Unclear(String label) {
        this.label = label;
    }

    public String label() {
        return label;
    }
}
