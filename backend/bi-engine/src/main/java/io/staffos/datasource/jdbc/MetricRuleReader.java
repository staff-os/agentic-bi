package io.staffos.datasource.jdbc;

import io.staffos.datasource.jdbc.CaseExpressionWriter.Fields;
import io.staffos.datasource.jdbc.CaseExpressionWriter.UnsupportedRule;
import io.staffos.datasource.jdbc.QueryRuleExtractor.ExtractionResult;
import io.staffos.semantic.model.Enums.AggFunction;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import org.apache.calcite.sql.JoinType;
import org.apache.calcite.sql.SqlBasicCall;
import org.apache.calcite.sql.SqlCall;
import org.apache.calcite.sql.SqlCharStringLiteral;
import org.apache.calcite.sql.SqlIdentifier;
import org.apache.calcite.sql.SqlJoin;
import org.apache.calcite.sql.SqlKind;
import org.apache.calcite.sql.SqlLiteral;
import org.apache.calcite.sql.SqlNode;
import org.apache.calcite.sql.SqlNodeList;
import org.apache.calcite.sql.SqlNumericLiteral;
import org.apache.calcite.sql.SqlOrderBy;
import org.apache.calcite.sql.SqlSelect;
import org.apache.calcite.sql.SqlWith;
import org.apache.calcite.sql.fun.SqlBetweenOperator;
import org.jspecify.annotations.Nullable;

/** 从语法树读取可以写进数据集的关联、过滤条件和指标公式。只接受能等价改写的写法，其余抛出 {@link UnsupportedRule} 并说明原因。 */
public final class MetricRuleReader {
    private static final Set<String> NOW =
            Set.of("CURRENT_DATE", "CURRENT_TIMESTAMP", "LOCALTIMESTAMP", "SYSDATE");

    private static final Set<SqlKind> RANGE =
            Set.of(
                    SqlKind.EQUALS,
                    SqlKind.LESS_THAN,
                    SqlKind.LESS_THAN_OR_EQUAL,
                    SqlKind.GREATER_THAN,
                    SqlKind.GREATER_THAN_OR_EQUAL,
                    SqlKind.BETWEEN);

    /**
     * 一次聚合。字段和表达式都为空时统计行数。
     *
     * @param field 直接聚合的字段标识；聚合表达式时为空
     * @param expression 计算字段表达式；直接聚合字段时为空
     */
    public record Aggregate(
            AggFunction function, @Nullable String field, @Nullable String expression) {}

    /**
     * 指标公式。
     *
     * @param denominator 比率的分母，普通聚合时为空
     */
    public record Formula(Aggregate value, @Nullable Aggregate denominator) {}

    /**
     * 一个过滤条件，运算符与指标口径中的写法相同。
     *
     * @param number 取值在 SQL 中是否写成数字
     */
    public record Condition(String field, String op, List<String> values, boolean number) {}

    /**
     * 整个 WHERE。
     *
     * @param period 是否含有主时间字段的日期范围；它由查询时间决定，不属于口径
     */
    public record Conditions(List<Condition> filters, boolean period) {}

    /** 一对关联列，主表列在前。 */
    public record Pair(String baseColumn, String lookupColumn) {}

    /**
     * 主表到一张关联表的等值关联。
     *
     * @param inner 内连接为真，左连接为假
     */
    public record TableJoin(String fingerprint, String lookup, boolean inner, List<Pair> keys) {}

    private final ExtractionResult source;
    private final Fields fields;

    public MetricRuleReader(ExtractionResult source, Fields fields) {
        this.source = source;
        this.fields = fields;
    }

    // ---------------------------------------------------------------- 指标

    /** 读取 SELECT 中别名为 {@code alias} 的聚合或比率。 */
    public Formula formula(String alias) {
        if (select().getHaving() != null || select().getQualify() != null) {
            throw new UnsupportedRule("SQL 用 HAVING 或 QUALIFY 筛掉了部分结果，指标无法带上这类条件");
        }
        List<SqlNode> found = new ArrayList<>();
        for (SqlNode item : select().getSelectList()) {
            if (item instanceof SqlBasicCall as
                    && as.getKind() == SqlKind.AS
                    && as.operand(1) instanceof SqlIdentifier name
                    && name.getSimple().equalsIgnoreCase(alias)) {
                found.add(as.operand(0));
            }
        }
        if (found.isEmpty()) {
            throw new UnsupportedRule("请在 SQL 中用 AS 为这个指标命名");
        }
        if (found.size() > 1) {
            throw new UnsupportedRule("SQL 中有多个同名的列，请使用不同的别名");
        }
        SqlNode n = found.getFirst();
        if (n.getKind() == SqlKind.DIVIDE) {
            SqlCall c = (SqlCall) n;
            return new Formula(
                    aggregate(withoutOne(c.operand(0))),
                    aggregate(withoutOne(withoutNullIf(c.operand(1)))));
        }
        return new Formula(aggregate(n), null);
    }

    private Aggregate aggregate(SqlNode n) {
        if (!(n instanceof SqlBasicCall c)) {
            throw notAggregate(n);
        }
        String name = c.getOperator().getName().toUpperCase(Locale.ROOT);
        if (!Set.of("SUM", "COUNT", "AVG", "MIN", "MAX").contains(name)) {
            throw notAggregate(n);
        }
        if (c.operandCount() != 1) {
            throw new UnsupportedRule("暂不支持对多列计数");
        }
        SqlLiteral quantifier = c.getFunctionQuantifier();
        boolean distinct = quantifier != null && "DISTINCT".equalsIgnoreCase(quantifier.toString());
        if (distinct && !"COUNT".equals(name)) {
            throw new UnsupportedRule("暂不支持 " + name + "(DISTINCT …)");
        }
        AggFunction function = distinct ? AggFunction.COUNT_DISTINCT : AggFunction.valueOf(name);
        SqlNode value = c.operand(0);
        if (value instanceof SqlIdentifier id && id.isStar() && id.names.size() > 1) {
            throw new UnsupportedRule("暂不支持 " + text(n) + "，它不计未匹配的行，与 COUNT(*) 不同");
        }
        boolean everyRow =
                value instanceof SqlIdentifier id && id.isStar()
                        || value instanceof SqlLiteral l && l.getValue() != null;
        if (function == AggFunction.COUNT && everyRow) {
            return new Aggregate(function, null, null);
        }
        if (!reads(value)) {
            throw new UnsupportedRule(text(n) + " 没有引用任何列");
        }
        return value instanceof SqlIdentifier id
                ? new Aggregate(function, column(id), null)
                : new Aggregate(
                        function, null, CaseExpressionWriter.expression(source, value, fields));
    }

    /** {@code NULLIF(x, 0)} 只用来避免除以零，平台的比率已经这样处理。 */
    private static SqlNode withoutNullIf(SqlNode n) {
        if (n instanceof SqlCall c
                && "NULLIF".equalsIgnoreCase(c.getOperator().getName())
                && c.operandCount() == 2
                && isNumber(c.operand(1), BigDecimal.ZERO)) {
            return c.operand(0);
        }
        return n;
    }

    /** 去掉只用来转成小数的 {@code * 1.0}。 */
    private static SqlNode withoutOne(SqlNode n) {
        if (n.getKind() != SqlKind.TIMES) {
            return n;
        }
        SqlCall c = (SqlCall) n;
        for (int i = 0; i < 2; i++) {
            SqlNode factor = c.operand(i);
            if (isNumber(factor, BigDecimal.ONE)) {
                return c.operand(1 - i);
            }
            if (factor instanceof SqlNumericLiteral) {
                throw new UnsupportedRule("比率中乘了 " + factor + "，请去掉倍数，改用百分比格式显示");
            }
        }
        return n;
    }

    private static boolean isNumber(SqlNode n, BigDecimal expected) {
        return n instanceof SqlNumericLiteral l
                && l.getValueAs(BigDecimal.class).compareTo(expected) == 0;
    }

    private static UnsupportedRule notAggregate(SqlNode n) {
        return new UnsupportedRule("只支持 SUM、COUNT、AVG、MIN、MAX，或两个聚合相除，不支持 " + text(n));
    }

    // ---------------------------------------------------------------- 过滤

    /** 读取 WHERE 的全部条件。指标必须带上所有条件，否则含义会改变，因此有一条不能改写就拒绝。 */
    public Conditions conditions(@Nullable String timeField) {
        SqlNode where = select().getWhere();
        if (where == null) {
            return new Conditions(List.of(), false);
        }
        List<Condition> out = new ArrayList<>();
        boolean period = false;
        for (SqlNode part : and(where)) {
            if (range(part, timeField)) {
                period = true;
            } else {
                out.add(condition(part));
            }
        }
        return new Conditions(List.copyOf(out), period);
    }

    /** 读取指纹对应的一个条件。 */
    public Condition condition(String fingerprint) {
        SqlNode n = source.nodeIndex().get(fingerprint);
        if (n == null) {
            throw new UnsupportedRule("源 SQL 中没有这个条件");
        }
        return condition(n);
    }

    private Condition condition(SqlNode n) {
        if (!(n instanceof SqlCall c) || !(c.operand(0) instanceof SqlIdentifier id)) {
            throw unsupported(n);
        }
        if (c.getKind() == SqlKind.IS_NULL) {
            return new Condition(column(id), "is_null", List.of(), false);
        }
        String op =
                switch (c.getKind()) {
                    case EQUALS -> "eq";
                    case NOT_EQUALS -> "ne";
                    case GREATER_THAN -> "gt";
                    case GREATER_THAN_OR_EQUAL -> "gte";
                    case LESS_THAN -> "lt";
                    case LESS_THAN_OR_EQUAL -> "lte";
                    case IN -> "in";
                    case NOT_IN -> "not_in";
                    default -> throw unsupported(n);
                };
        List<SqlNode> values =
                c.operand(1) instanceof SqlNodeList l ? l.getList() : List.of(c.operand(1));
        long texts = values.stream().filter(SqlCharStringLiteral.class::isInstance).count();
        if (texts > 0 && texts < values.size()) {
            throw unsupported(n);
        }
        return new Condition(
                column(id), op, values.stream().map(v -> value(v, n)).toList(), texts == 0);
    }

    /** 主时间字段与固定范围比较。排除某天、按月份取数等条件不是连续范围，不在此列。 */
    private boolean range(SqlNode n, @Nullable String timeField) {
        if (timeField == null
                || !(n instanceof SqlCall c)
                || !RANGE.contains(c.getKind())
                || c.getOperator() instanceof SqlBetweenOperator b && b.isNegated()) {
            return false;
        }
        int columns = 0;
        for (SqlNode o : c.getOperandList()) {
            if (o instanceof SqlIdentifier id && !today(id)) {
                if (!column(id).equals(timeField)) {
                    return false;
                }
                columns++;
            } else if (reads(o)) {
                return false;
            }
        }
        return columns == 1;
    }

    /** 不带括号的当前日期函数在语法树中也是标识符。 */
    private static boolean today(SqlIdentifier id) {
        return id.isSimple() && NOW.contains(id.getSimple().toUpperCase(Locale.ROOT));
    }

    /** 表达式是否读取了列或子查询。 */
    private static boolean reads(SqlNode n) {
        return switch (n) {
            case SqlIdentifier id -> !today(id);
            case SqlSelect s -> true;
            case SqlNodeList l ->
                    l.stream().filter(Objects::nonNull).anyMatch(MetricRuleReader::reads);
            case SqlCall c ->
                    c.getOperandList().stream()
                            .filter(Objects::nonNull)
                            .anyMatch(MetricRuleReader::reads);
            default -> false;
        };
    }

    private static String value(SqlNode n, SqlNode whole) {
        if (n.getKind() == SqlKind.MINUS_PREFIX
                && ((SqlCall) n).operand(0) instanceof SqlNumericLiteral l) {
            return l.getValueAs(BigDecimal.class).negate().toPlainString();
        }
        if (n instanceof SqlNumericLiteral l) {
            return l.getValueAs(BigDecimal.class).toPlainString();
        }
        if (n instanceof SqlCharStringLiteral l) {
            String text = l.getValueAs(String.class);
            if (text.indexOf('\\') >= 0) {
                // 反斜杠在 MySQL 系中是转义符，在其他库中是普通字符。
                throw new UnsupportedRule("暂不支持含反斜杠的文本");
            }
            return text;
        }
        throw unsupported(whole);
    }

    private static UnsupportedRule unsupported(SqlNode n) {
        return new UnsupportedRule("过滤条件「" + text(n) + "」不能写进指标口径，只支持列与固定数字或文本比较，以及 IN 和 IS NULL");
    }

    // ---------------------------------------------------------------- 关联

    /** FROM 中的全部关联。有子查询、公用表表达式或重复的表时拒绝。 */
    public List<TableJoin> joins(String baseTable) {
        List<TableJoin> out = new ArrayList<>();
        List<String> tables = new ArrayList<>();
        walk(select().getFrom(), baseTable, tables, out);
        if (new HashSet<>(tables).size() < tables.size()) {
            throw new UnsupportedRule("SQL 中同一张表出现了多次，无法对应到数据集的关联");
        }
        if (tables.stream().noneMatch(baseTable::equalsIgnoreCase)) {
            throw new UnsupportedRule("SQL 没有读取数据集的主表 " + baseTable);
        }
        return List.copyOf(out);
    }

    private void walk(
            @Nullable SqlNode from, String base, List<String> tables, List<TableJoin> out) {
        if (from instanceof SqlJoin j) {
            walk(j.getLeft(), base, tables, out);
            walk(j.getRight(), base, tables, out);
            out.add(join(j, base));
            return;
        }
        SqlNode table =
                from instanceof SqlBasicCall as && as.getKind() == SqlKind.AS
                        ? as.operand(0)
                        : from;
        if (!(table instanceof SqlIdentifier id)
                || !source.tables()
                        .containsValue(String.join(".", id.names).toLowerCase(Locale.ROOT))) {
            throw new UnsupportedRule("SQL 从子查询或公用表表达式取数，请改为直接读取物理表");
        }
        tables.add(id.names.getLast().toLowerCase(Locale.ROOT));
    }

    private TableJoin join(SqlJoin j, String base) {
        SqlNode on = j.getCondition();
        if (on == null || on instanceof SqlNodeList || j.isNatural()) {
            throw new UnsupportedRule("关联需要用 ON 写明相等的列");
        }
        List<Pair> keys = new ArrayList<>();
        String lookup = null;
        for (SqlNode part : and(on)) {
            if (part.getKind() != SqlKind.EQUALS
                    || !(((SqlCall) part).operand(0) instanceof SqlIdentifier l)
                    || !(((SqlCall) part).operand(1) instanceof SqlIdentifier r)) {
                throw new UnsupportedRule("关联条件「" + text(part) + "」不是两列相等");
            }
            String left = CaseExpressionWriter.table(source, l);
            String right = CaseExpressionWriter.table(source, r);
            boolean baseFirst = left.equalsIgnoreCase(base);
            if (baseFirst == right.equalsIgnoreCase(base)) {
                throw new UnsupportedRule("关联条件「" + text(part) + "」没有直接连到主表 " + base);
            }
            String other = baseFirst ? right : left;
            if (lookup != null && !lookup.equals(other)) {
                throw new UnsupportedRule("一个关联条件中涉及了两张关联表");
            }
            lookup = other;
            keys.add(
                    baseFirst
                            ? new Pair(l.names.getLast(), r.names.getLast())
                            : new Pair(r.names.getLast(), l.names.getLast()));
        }
        boolean inner = j.getJoinType() == JoinType.INNER;
        if (!inner && !(j.getJoinType() == JoinType.LEFT && isTable(j.getRight(), lookup))) {
            throw new UnsupportedRule("只支持内连接，以及从主表出发的左连接");
        }
        return new TableJoin(
                QueryRuleExtractor.fingerprint(on), Objects.requireNonNull(lookup), inner, keys);
    }

    private static boolean isTable(SqlNode n, @Nullable String table) {
        SqlNode t = n instanceof SqlBasicCall as && as.getKind() == SqlKind.AS ? as.operand(0) : n;
        return t instanceof SqlIdentifier id && id.names.getLast().equalsIgnoreCase(table);
    }

    // ---------------------------------------------------------------- 公共

    private SqlSelect select() {
        SqlNode n = source.rootNode();
        while (!(n instanceof SqlSelect)) {
            n =
                    switch (n) {
                        case SqlOrderBy o -> o.query;
                        case SqlWith w -> w.body;
                        default -> throw new UnsupportedRule("UNION 等合并查询无法对应到一个指标，请拆成单个 SELECT");
                    };
        }
        return (SqlSelect) n;
    }

    private String column(SqlIdentifier id) {
        return CaseExpressionWriter.column(source, id, fields);
    }

    private static List<SqlNode> and(SqlNode n) {
        if (n.getKind() != SqlKind.AND) {
            return List.of(n);
        }
        return ((SqlCall) n).getOperandList().stream().flatMap(x -> and(x).stream()).toList();
    }

    private static String text(SqlNode n) {
        return n.toString().replace("`", "").replaceAll("\\s+", " ").strip();
    }
}
