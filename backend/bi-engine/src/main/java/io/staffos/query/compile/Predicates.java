package io.staffos.query.compile;

import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.semantic.model.Dataset.DatasetField;
import io.staffos.semantic.model.Dimension;
import io.staffos.semantic.model.Enums.SemanticType;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import org.jspecify.annotations.Nullable;

/** Builds parameterized predicates; values are always bound, never inlined. */
final class Predicates {
    private Predicates() {}

    static List<Object> values(@Nullable Object raw, @Nullable Dimension dim, DatasetField f) {
        List<Object> in = new ArrayList<>();
        if (raw instanceof List<?> l) {
            in.addAll(l);
        } else if (raw != null) {
            in.add(raw);
        }
        List<Object> out = new ArrayList<>();
        for (Object v : in) {
            if (v instanceof String s && dim != null) {
                out.add(stored(dim.normalize(s), f));
            } else if (v instanceof String s && f.semanticType() == SemanticType.TIME) {
                try {
                    out.add(LocalDate.parse(s));
                } catch (java.time.format.DateTimeParseException e) {
                    throw new BiException(
                            ErrorCode.INVALID_QUERY, f.key() + " values must be YYYY-MM-DD");
                }
            } else {
                out.add(v);
            }
        }
        return out;
    }

    /** 数据集中的指标条件以文本保存，按字段类型转换后再比较；YAML 中已有类型的取值不变。 */
    static List<Object> typed(List<Object> values, DatasetField f) {
        String type = f.dataType().toUpperCase(java.util.Locale.ROOT);
        boolean number = type.matches(".*(?:INT|DEC|NUM|DOUBLE|FLOAT|REAL|MONEY|SERIAL).*");
        boolean bool = type.startsWith("BOOL");
        return values.stream()
                .map(v -> {
                    if (!(v instanceof String s)) {
                        return v;
                    }
                    if (number && s.matches("-?[0-9]{1,30}(?:\\.[0-9]{1,30})?")) {
                        return (Object) new java.math.BigDecimal(s);
                    }
                    return bool && s.strip().matches("(?i)true|false")
                            ? (Object) Boolean.valueOf(s.strip())
                            : s;
                })
                .toList();
    }

    /** 状态码常以整数存储，PostgreSQL 等库不接受用文本参数比较整数列。 */
    private static Object stored(String value, DatasetField f) {
        return f.dataType()
                                .toUpperCase(java.util.Locale.ROOT)
                                .matches("(?:TINY|SMALL|MEDIUM|BIG)?INT.*")
                        && value.matches("-?[0-9]{1,18}")
                ? (Object) Long.valueOf(value)
                : value;
    }

    /** A list split into several where the database limits its length. */
    private static Sql parts(String expr, boolean in, List<Object> values, Dialect dialect) {
        int max = dialect.listLimit();
        Sql sql = new Sql().add("(");
        for (int from = 0; from < values.size(); from += max) {
            List<Object> part = values.subList(from, Math.min(from + max, values.size()));
            sql.add(from == 0 ? "" : in ? " OR " : " AND ")
                    .add(predicate(expr, in ? "in" : "not_in", part, dialect));
        }
        return sql.add(")");
    }

    static Sql predicate(String expr, String op, List<Object> values, Dialect dialect) {
        if (values.size() > dialect.listLimit() && ("in".equals(op) || "not_in".equals(op))) {
            return parts(expr, "in".equals(op), values, dialect);
        }
        Sql sql = new Sql();
        switch (op) {
            case "eq" -> sql.add(expr + " = ").param(values.get(0), dialect);
            case "ne" -> sql.add(expr + " <> ").param(values.get(0), dialect);
            case "gt" -> sql.add(expr + " > ").param(values.get(0), dialect);
            case "gte" -> sql.add(expr + " >= ").param(values.get(0), dialect);
            case "lt" -> sql.add(expr + " < ").param(values.get(0), dialect);
            case "lte" -> sql.add(expr + " <= ").param(values.get(0), dialect);
            case "like" -> sql.add(expr + " LIKE ").param(values.get(0), dialect);
            case "between" ->
                    sql.add(expr + " BETWEEN ")
                            .param(values.get(0), dialect)
                            .add(" AND ")
                            .param(values.get(1), dialect);
            case "is_null" ->
                    sql.add(
                            expr
                                    + (values.isEmpty() || Boolean.TRUE.equals(values.get(0))
                                            ? " IS NULL"
                                            : " IS NOT NULL"));
            case "in", "not_in" -> {
                sql.add(expr + ("in".equals(op) ? " IN (" : " NOT IN ("));
                for (int i = 0; i < values.size(); i++) {
                    sql.add(i == 0 ? "" : ", ").param(values.get(i), dialect);
                }
                sql.add(")");
            }
            default -> throw new BiException(ErrorCode.INVALID_QUERY, "Unsupported operator " + op);
        }
        return sql;
    }

    /** 授权成员探测可同时包含名称和编号。数值列只探测可表示的数值，不能把非法文本转成零。 */
    static Sql probe(DatasetField field, List<String> candidates, Dialect dialect) {
        var type = field.dataType().strip().toUpperCase(java.util.Locale.ROOT);
        if (!type.matches(
                "(?:(?:TINY|SMALL|MEDIUM|BIG)?INT(?:EGER|[248])?|SERIAL|BIGSERIAL|NUMERIC|DECIMAL|NUMBER|FLOAT|REAL|DOUBLE(?:"
                    + " PRECISION)?)(?:\\([0-9, ]+\\))?(?: UNSIGNED)?")) {
            return inList(field.expr(), candidates, false, dialect);
        }
        var numbers =
                candidates.stream()
                        .filter(s -> s.matches("[+-]?[0-9]{1,38}(?:\\.[0-9]{1,38})?"))
                        .map(s -> (Object) new java.math.BigDecimal(s))
                        .distinct()
                        .toList();
        return numbers.isEmpty()
                ? new Sql().add("1 = 0")
                : predicate(field.expr(), "in", numbers, dialect);
    }

    static Sql inList(String expr, List<String> values, boolean exclude, Dialect dialect) {
        if (values.isEmpty()) {
            return new Sql().add("1 = 0");
        }
        return predicate(expr, exclude ? "not_in" : "in", new ArrayList<>(values), dialect);
    }
}
