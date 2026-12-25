package io.staffos.datasource.jdbc;

import io.staffos.datasource.jdbc.QueryRuleExtractor.ExtractionResult;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.apache.calcite.sql.SqlBasicCall;
import org.apache.calcite.sql.SqlCall;
import org.apache.calcite.sql.SqlCharStringLiteral;
import org.apache.calcite.sql.SqlFunction;
import org.apache.calcite.sql.SqlIdentifier;
import org.apache.calcite.sql.SqlKind;
import org.apache.calcite.sql.SqlLiteral;
import org.apache.calcite.sql.SqlNode;
import org.apache.calcite.sql.SqlNodeList;
import org.apache.calcite.sql.SqlNumericLiteral;
import org.apache.calcite.sql.fun.SqlBetweenOperator;
import org.apache.calcite.sql.fun.SqlCase;
import org.jspecify.annotations.Nullable;

/** 把抽取到的 {@code CASE WHEN} 改写成计算字段表达式：列写成 {@code [字段标识]}，不支持的语法直接拒绝，不做近似替换。 */
public final class CaseExpressionWriter {
    /** 在各数据库和计算字段中含义相同的函数。 */
    private static final Set<String> FUNCTIONS =
            Set.of("COALESCE", "ABS", "ROUND", "UPPER", "LOWER");

    /** 规则不能写成计算字段，消息可直接显示给用户。 */
    public static final class UnsupportedRule extends RuntimeException {
        private static final long serialVersionUID = 1L;

        public UnsupportedRule(String message) {
            super(message);
        }
    }

    /** 找到物理列对应的字段标识；找不到时抛出 {@link UnsupportedRule}。 */
    @FunctionalInterface
    public interface Fields {
        String keyOf(String table, String column);
    }

    private final Map<String, String> tables;
    private final Fields fields;

    private CaseExpressionWriter(Map<String, String> tables, Fields fields) {
        this.tables = tables;
        this.fields = fields;
    }

    /** 改写别名为 {@code alias} 的规则。 */
    public static String write(ExtractionResult source, String alias, Fields fields) {
        SqlCase rule = source.cases().get(alias);
        if (rule == null) {
            throw new UnsupportedRule("源 SQL 中没有这条规则");
        }
        return new CaseExpressionWriter(source.tables(), fields).caseWhen(rule);
    }

    /** 改写任意标量表达式。 */
    static String expression(ExtractionResult source, SqlNode node, Fields fields) {
        return new CaseExpressionWriter(source.tables(), fields).write(node);
    }

    /** 列对应的字段标识。 */
    static String column(ExtractionResult source, SqlIdentifier id, Fields fields) {
        return new CaseExpressionWriter(source.tables(), fields).field(id);
    }

    /** 列所在的物理表，不含 Schema。 */
    static String table(ExtractionResult source, SqlIdentifier id) {
        return new CaseExpressionWriter(source.tables(), (table, column) -> table).field(id);
    }

    private String caseWhen(SqlCase c) {
        if (c.getValueOperand() != null) {
            throw new UnsupportedRule("暂不支持这种 CASE 写法");
        }
        StringBuilder sb = new StringBuilder("CASE");
        SqlNodeList when = c.getWhenOperands();
        for (int i = 0; i < when.size(); i++) {
            sb.append(" WHEN ")
                    .append(write(when.get(i)))
                    .append(" THEN ")
                    .append(write(c.getThenOperands().get(i)));
        }
        SqlNode otherwise = c.getElseOperand();
        if (otherwise != null && !(otherwise instanceof SqlLiteral l && l.getValue() == null)) {
            sb.append(" ELSE ").append(write(otherwise));
        }
        return sb.append(" END").toString();
    }

    private String write(SqlNode n) {
        return switch (n) {
            case SqlCase c -> caseWhen(c);
            case SqlLiteral l -> literal(l);
            case SqlIdentifier id -> "[" + field(id) + "]";
            case SqlCall c -> call(c);
            default -> throw unsupported(n.getKind().sql);
        };
    }

    private String call(SqlCall c) {
        return switch (c.getKind()) {
            case AND, OR -> logic(c);
            case NOT -> "NOT " + operand(c.operand(0));
            case EQUALS -> infix(c, "=");
            case NOT_EQUALS -> infix(c, "<>");
            case LESS_THAN -> infix(c, "<");
            case LESS_THAN_OR_EQUAL -> infix(c, "<=");
            case GREATER_THAN -> infix(c, ">");
            case GREATER_THAN_OR_EQUAL -> infix(c, ">=");
            case PLUS -> infix(c, "+");
            case MINUS -> infix(c, "-");
            case TIMES -> infix(c, "*");
            case MINUS_PREFIX -> "-" + operand(c.operand(0));
            case IS_NULL -> operand(c.operand(0)) + " IS NULL";
            case IS_NOT_NULL -> operand(c.operand(0)) + " IS NOT NULL";
            case IN -> in(c, " IN (");
            case NOT_IN -> in(c, " NOT IN (");
            case BETWEEN -> between(c);
            default -> function(c);
        };
    }

    private String infix(SqlCall c, String op) {
        if (c.operandCount() != 2) {
            throw unsupported(c.getOperator().getName());
        }
        return operand(c.operand(0)) + " " + op + " " + operand(c.operand(1));
    }

    /** 同级的 AND 或 OR 展开成一层，避免超过表达式的嵌套上限。 */
    private String logic(SqlCall c) {
        List<SqlNode> parts = new ArrayList<>();
        flatten(c, c.getKind(), parts);
        return parts.stream()
                .map(p ->
                        Set.of(SqlKind.AND, SqlKind.OR, SqlKind.BETWEEN).contains(p.getKind())
                                ? "(" + write(p) + ")"
                                : write(p))
                .collect(Collectors.joining(" " + c.getKind().sql + " "));
    }

    private static void flatten(SqlNode n, SqlKind kind, List<SqlNode> out) {
        if (n instanceof SqlCall c && c.getKind() == kind) {
            c.getOperandList().forEach(x -> flatten(x, kind, out));
        } else {
            out.add(n);
        }
    }

    private String in(SqlCall c, String op) {
        if (!(c.operand(1) instanceof SqlNodeList values)) {
            throw new UnsupportedRule("暂不支持子查询");
        }
        return operand(c.operand(0))
                + op
                + values.stream().map(this::operand).collect(Collectors.joining(", "))
                + ")";
    }

    private String between(SqlCall c) {
        if (!(c.getOperator() instanceof SqlBetweenOperator op)
                || op.flag == SqlBetweenOperator.Flag.SYMMETRIC) {
            throw unsupported(c.getOperator().getName());
        }
        String x = operand(c.operand(0));
        String low = operand(c.operand(1));
        String high = operand(c.operand(2));
        return op.isNegated()
                ? x + " < " + low + " OR " + x + " > " + high
                : x + " >= " + low + " AND " + x + " <= " + high;
    }

    private String function(SqlCall c) {
        String name = c.getOperator().getName().toUpperCase(Locale.ROOT);
        if (!(c instanceof SqlBasicCall)
                || !(c.getOperator() instanceof SqlFunction)
                || !FUNCTIONS.contains(name)) {
            throw unsupported(name);
        }
        return name
                + "("
                + c.getOperandList().stream().map(this::write).collect(Collectors.joining(", "))
                + ")";
    }

    /** 作为运算的一侧时，除常量、字段、函数和 CASE 外都加括号。 */
    private String operand(SqlNode n) {
        boolean plain =
                !(n instanceof SqlCall c)
                        || c instanceof SqlCase
                        || c.getOperator() instanceof SqlFunction;
        return plain ? write(n) : "(" + write(n) + ")";
    }

    private static String literal(SqlLiteral l) {
        if (l.getValue() == null) {
            return "NULL";
        }
        if (l instanceof SqlNumericLiteral) {
            return l.getValueAs(BigDecimal.class).toPlainString();
        }
        if (l instanceof SqlCharStringLiteral) {
            String text = l.getValueAs(String.class);
            if (text.indexOf('\\') >= 0) {
                // 反斜杠在 MySQL 系中是转义符，在其他库中是普通字符。
                throw new UnsupportedRule("暂不支持含反斜杠的文本");
            }
            return "'" + text.replace("'", "''") + "'";
        }
        if (l.getValue() instanceof Boolean b) {
            return b ? "TRUE" : "FALSE";
        }
        throw unsupported("常量 " + l);
    }

    private String field(SqlIdentifier id) {
        if (id.isStar()) {
            throw unsupported("*");
        }
        int last = id.names.size() - 1;
        String column = id.names.get(last);
        String table =
                tableOf(String.join(".", id.names.subList(0, last)).toLowerCase(Locale.ROOT));
        if (table == null || table.isEmpty()) {
            throw new UnsupportedRule("无法确定列 " + id + " 来自哪张物理表，请写明表别名，且不要取自子查询");
        }
        String name = simple(table);
        if (tables.values().stream().filter(t -> simple(t).equals(name)).count() > 1) {
            throw new UnsupportedRule("表 " + name + " 在 SQL 中关联了多次，无法确定列 " + id + " 对应的字段");
        }
        return fields.keyOf(name, column);
    }

    /** 列限定名对应的物理表。没有写限定名时，只有一张表才能确定。 */
    private @Nullable String tableOf(String qualifier) {
        if (qualifier.isEmpty()) {
            return tables.size() == 1 ? tables.values().iterator().next() : null;
        }
        String table = tables.get(qualifier);
        return table == null && tables.containsValue(qualifier) ? qualifier : table;
    }

    private static String simple(String table) {
        return table.substring(table.lastIndexOf('.') + 1);
    }

    private static UnsupportedRule unsupported(String what) {
        return new UnsupportedRule("计算字段暂不支持 " + what);
    }
}
