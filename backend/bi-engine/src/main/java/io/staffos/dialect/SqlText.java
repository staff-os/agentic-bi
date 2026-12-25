package io.staffos.dialect;

/** 仅用于必须写入 SQL 的文本常量，可绑定的查询参数仍由驱动处理。 */
public enum SqlText {
    STANDARD("'"),
    BACKSLASH("'"),
    UNICODE("N'");
    private final String prefix;

    SqlText(String prefix) {
        this.prefix = prefix;
    }

    public String quote(String value) {
        String escaped = value.replace("'", "''");
        if (this == BACKSLASH) {
            escaped = escaped.replace("\\", "\\\\");
        }
        return prefix + escaped + "'";
    }
}
