package io.staffos.modeling;

/** 表角色先参与推理，最后才转换为已有接口使用的标签。 */
enum TableKind {
    HISTORY("历史版本表"),
    BRIDGE("桥表"),
    REFERENCE("维表"),
    SNAPSHOT("快照表"),
    SUMMARY("日汇总事实表"),
    DETAIL("明细事实表"),
    UNKNOWN("待确认");

    private final String label;

    TableKind(String label) {
        this.label = label;
    }

    String label() {
        return label;
    }

    boolean canCountRows() {
        return this == DETAIL || this == UNKNOWN;
    }

    boolean canMeasure() {
        return this != HISTORY && this != BRIDGE && this != REFERENCE;
    }
}
