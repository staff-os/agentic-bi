package io.staffos.dialect;

import java.util.Locale;

/** 已发布语义模型使用的 SQL 方言，与连接协议分开维护。 */
public enum DialectId {
    H2("h2"),
    POSTGRES("postgres"),
    STARROCKS("starrocks"),
    MYSQL("mysql"),
    SQLSERVER("sqlserver"),
    ORACLE("oracle"),
    CLICKHOUSE("clickhouse");

    private final String storedName;

    DialectId(String storedName) {
        this.storedName = storedName;
    }

    public String storedName() {
        return storedName;
    }

    public static DialectId fromName(String name) {
        if (name == null) {
            throw new IllegalArgumentException("Missing dialect");
        }
        String normalized = name.toLowerCase(Locale.ROOT);
        return switch (normalized) {
            case "postgresql" -> POSTGRES;
            case "doris" -> STARROCKS;
            default -> {
                for (DialectId id : values()) {
                    if (id.storedName.equals(normalized)) {
                        yield id;
                    }
                }
                throw new IllegalArgumentException("Unsupported dialect " + name);
            }
        };
    }
}
