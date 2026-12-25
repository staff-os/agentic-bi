package io.staffos.freshness;

/** Whether a dataset's data is as current as declared. */
public enum FreshnessStatus {
    FRESH("正常"),
    LATE("延迟"),
    UNKNOWN("未知"),
    UNDECLARED("未声明");

    private final String label;

    FreshnessStatus(String label) {
        this.label = label;
    }

    public String label() {
        return label;
    }
}
