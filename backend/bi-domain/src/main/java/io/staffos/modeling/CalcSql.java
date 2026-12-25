package io.staffos.modeling;

import io.staffos.modeling.CalcExpression.Binary;
import io.staffos.modeling.CalcExpression.CalcError;
import io.staffos.modeling.CalcExpression.Call;
import io.staffos.modeling.CalcExpression.Case;
import io.staffos.modeling.CalcExpression.In;
import io.staffos.modeling.CalcExpression.IsNull;
import io.staffos.modeling.CalcExpression.Node;
import io.staffos.modeling.CalcExpression.Ref;
import io.staffos.modeling.CalcExpression.Unary;
import io.staffos.modeling.CalcExpression.When;
import io.staffos.modeling.DatasetSpec.Calc;
import io.staffos.modeling.DatasetSpec.FieldSpec;
import io.staffos.modeling.DatasetSpec.Group;
import io.staffos.semantic.model.Enums.SemanticType;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.StringJoiner;

/**
 * 对计算字段做类型检查，按 {@link CalcRenderer} 的规则生成 SQL。常量按目标库转义，字段写为 {@code alias.column}，嵌套计算字段最多展开 {@link
 * #MAX_INLINE} 层。
 */
public final class CalcSql {
    /** How deep calculated fields may refer to each other. */
    public static final int MAX_INLINE = 3;

    /** Most fields one expression may refer to. */
    public static final int MAX_REFS = 20;

    /** Value types of expressions. */
    public enum Type {
        NUMBER("数字"),
        TEXT("文本"),
        DATE("日期"),
        BOOL("是/否"),
        NULL("空值");

        private final String label;

        Type(String label) {
            this.label = label;
        }

        public String label() {
            return label;
        }
    }

    /**
     * A translated field.
     *
     * @param sql the SQL expression
     * @param type its value type
     * @param uses table aliases it reads
     * @param sensitivity the highest sensitivity of the columns it reads
     * @param refs 所有依赖字段
     * @param directRefs 当前层直接引用的字段
     */
    public record Rendered(
            String sql,
            Type type,
            List<String> uses,
            int sensitivity,
            List<String> refs,
            List<String> directRefs) {}

    private record Typed(String sql, Type type) {}

    private final DatasetSpec spec;
    private final CalcRenderer dialect;
    private final Deque<String> stack = new ArrayDeque<>();
    private final Set<String> uses = new LinkedHashSet<>();
    private final Set<String> directRefs = new LinkedHashSet<>();
    private final Set<String> refs = new LinkedHashSet<>();
    private int sensitivity;
    private int refCount;

    private CalcSql(DatasetSpec spec, String dialect) {
        this.spec = spec;
        this.dialect = CalcRenderer.of(dialect);
    }

    /** Translates a field of the spec (calculated or not) or throws {@link CalcError}. */
    public static Rendered render(DatasetSpec spec, FieldSpec field, String dialect) {
        CalcSql c = new CalcSql(spec, dialect);
        Typed t = c.field(field, true);
        if (field.role() == SemanticType.MEASURE && t.type() != Type.NUMBER) {
            throw new CalcError(0, "度量字段的结果必须是数字，当前是" + t.type().label());
        }
        String sql = t.sql();
        Type type = t.type();
        if (type == Type.BOOL) {
            sql =
                    "CASE WHEN "
                            + sql
                            + " THEN "
                            + c.dialect.literal("是")
                            + " WHEN NOT ("
                            + sql
                            + ") THEN "
                            + c.dialect.literal("否")
                            + " END";
            type = Type.TEXT;
        }
        return new Rendered(
                sql,
                type,
                List.copyOf(c.uses),
                c.sensitivity,
                List.copyOf(c.refs),
                List.copyOf(c.directRefs));
    }

    /** The data type name a calculated field of this type is described with. */
    public static String dataType(Type type) {
        return switch (type) {
            case NUMBER -> "DECIMAL";
            case DATE -> "DATE";
            case BOOL -> "BOOLEAN";
            default -> "VARCHAR";
        };
    }

    /** The value type of a column with this SQL type name. */
    public static Type typeOf(String dataType) {
        String t = dataType == null ? "" : dataType.toUpperCase(Locale.ROOT);
        if (t.matches(".*(INT|DEC|NUM|DOUBLE|FLOAT|REAL|NUMBER|MONEY).*")) {
            return Type.NUMBER;
        }
        if (t.matches(".*(DATE|TIME).*")) {
            return Type.DATE;
        }
        if (t.startsWith("BOOL") || t.equals("BIT")) {
            return Type.BOOL;
        }
        return Type.TEXT;
    }

    // ------------------------------------------------------------------ fields

    private Typed field(FieldSpec f, boolean top) {
        if (stack.size() == 1) {
            directRefs.add(f.key());
        }
        Calc calc = f.calc();
        if (calc == null) {
            uses.add(f.alias());
            sensitivity = Math.max(sensitivity, f.sensitivity());
            String column = f.alias() + "." + f.column();
            Type type = typeOf(f.dataType());
            return new Typed(top ? column : dialect.column(column, f.dataType(), type), type);
        }
        if (stack.contains(f.key())) {
            throw new CalcError(0, "计算字段循环引用：" + String.join(" → ", stack) + " → " + f.key());
        }
        if (stack.size() >= MAX_INLINE) {
            throw new CalcError(0, "计算字段最多互相引用 " + MAX_INLINE + " 层");
        }
        stack.push(f.key());
        try {
            sensitivity = Math.max(sensitivity, f.sensitivity());
            Typed t = calc.group() ? group(f, calc) : expression(f, calc);
            return top ? t : new Typed("(" + t.sql() + ")", t.type());
        } catch (CalcError e) {
            if (top) {
                throw e;
            }
            throw new CalcError(0, "引用的计算字段「" + f.name() + "」有错误：" + e.describe());
        } finally {
            stack.pop();
        }
    }

    private Typed expression(FieldSpec f, Calc calc) {
        String text = calc.expression();
        if (text == null) {
            throw new CalcError(0, "计算字段「" + f.name() + "」缺少表达式");
        }
        return node(CalcExpression.parse(text));
    }

    private FieldSpec resolve(String name, int pos) {
        List<FieldSpec> byKey = spec.fields().stream().filter(x -> x.key().equals(name)).toList();
        if (!byKey.isEmpty()) {
            return byKey.get(0);
        }
        List<FieldSpec> byName = spec.fields().stream().filter(x -> x.name().equals(name)).toList();
        if (byName.size() > 1) {
            throw new CalcError(pos, "有多个字段叫「" + name + "」，请用字段标识");
        }
        if (byName.isEmpty()) {
            throw new CalcError(pos, "未知字段「" + name + "」");
        }
        return byName.get(0);
    }

    // ------------------------------------------------------------------ expressions

    private Typed node(Node n) {
        return switch (n) {
            case CalcExpression.Num x -> new Typed(x.value().toPlainString(), Type.NUMBER);
            case CalcExpression.Str x -> new Typed(dialect.literal(x.value()), Type.TEXT);
            case CalcExpression.Bool x -> new Typed(dialect.constant(x.value()), Type.BOOL);
            case CalcExpression.Null x -> new Typed("NULL", Type.NULL);
            case Ref x -> ref(x);
            case Unary x -> unary(x);
            case Binary x -> binary(x);
            case IsNull x ->
                    new Typed(
                            "("
                                    + value(node(x.operand()))
                                    + (x.negated() ? " IS NOT NULL)" : " IS NULL)"),
                            Type.BOOL);
            case In x -> in(x);
            case Call x -> call(x);
            case Case x -> caseWhen(x);
        };
    }

    private Typed ref(Ref r) {
        if (++refCount > MAX_REFS) {
            throw new CalcError(r.pos(), "一个表达式最多引用 " + MAX_REFS + " 个字段");
        }
        FieldSpec f = resolve(r.name(), r.pos());
        refs.add(f.key());
        try {
            return field(f, false);
        } catch (CalcError e) {
            throw new CalcError(r.pos(), e.getMessage());
        }
    }

    private Typed unary(Unary u) {
        Typed t = node(u.operand());
        if (u.op().equals("NOT")) {
            need(t, Type.BOOL, u.pos(), "NOT");
            return new Typed("(NOT " + condition(t) + ")", Type.BOOL);
        }
        need(t, Type.NUMBER, u.pos(), "负号");
        return new Typed("(-" + t.sql() + ")", Type.NUMBER);
    }

    private Typed binary(Binary b) {
        Typed l = node(b.left());
        Typed r = node(b.right());
        switch (b.op()) {
            case "AND", "OR" -> {
                need(l, Type.BOOL, b.pos(), b.op());
                need(r, Type.BOOL, b.pos(), b.op());
                return new Typed(
                        "(" + condition(l) + " " + b.op() + " " + condition(r) + ")", Type.BOOL);
            }
            case "+", "-", "*" -> {
                if (b.op().equals("+") && (l.type() == Type.TEXT || r.type() == Type.TEXT)) {
                    throw new CalcError(b.pos(), "文本不能用 + 连接，请用 CONCAT(a, b)");
                }
                need(l, Type.NUMBER, b.pos(), b.op());
                need(r, Type.NUMBER, b.pos(), b.op());
                return new Typed(
                        "("
                                + dialect.number(l.sql())
                                + " "
                                + b.op()
                                + " "
                                + dialect.number(r.sql())
                                + ")",
                        Type.NUMBER);
            }
            case "/" -> {
                need(l, Type.NUMBER, b.pos(), "/");
                need(r, Type.NUMBER, b.pos(), "/");
                return new Typed(dialect.divide(l.sql(), r.sql()), Type.NUMBER);
            }
            case "%" -> {
                need(l, Type.NUMBER, b.pos(), "%");
                need(r, Type.NUMBER, b.pos(), "%");
                return new Typed(dialect.modulo(l.sql(), r.sql()), Type.NUMBER);
            }
            default -> {
                comparable(l, r, b.pos(), b.op());
                boolean exact = integer(b.left()) || integer(b.right());
                return new Typed(
                        "("
                                + compared(l, r, exact)
                                + " "
                                + b.op()
                                + " "
                                + compared(r, l, exact)
                                + ")",
                        Type.BOOL);
            }
        }
    }

    private Typed in(In in) {
        Typed operand = node(in.operand());
        boolean exact = in.values().stream().allMatch(CalcSql::integer);
        List<String> list = new ArrayList<>();
        Typed other = operand;
        for (Node v : in.values()) {
            Typed t = node(v);
            comparable(operand, t, v.pos(), "IN");
            list.add(compared(t, operand, exact));
            other = t;
        }
        return new Typed(
                "("
                        + compared(operand, other, exact)
                        + (in.negated() ? " NOT IN (" : " IN (")
                        + CalcRenderer.joined(list)
                        + "))",
                Type.BOOL);
    }

    /** One side of a comparison, given the other. */
    private String compared(Typed t, Typed other, boolean exact) {
        if (t.type() == Type.TEXT && other.type() == Type.DATE) {
            return dialect.dateText(t.sql());
        }
        return t.type() == Type.NUMBER && exact ? t.sql() : value(t);
    }

    private static boolean integer(Node n) {
        return n instanceof CalcExpression.Num x && x.value().stripTrailingZeros().scale() <= 0;
    }

    /** An expression where its value is needed, also next to values of the same type. */
    private String value(Typed t) {
        return switch (t.type()) {
            case BOOL -> dialect.flag(t.sql());
            case NUMBER -> dialect.number(t.sql());
            default -> t.sql();
        };
    }

    /** An expression where a condition is needed. */
    private String condition(Typed t) {
        return t.type() == Type.NULL ? dialect.unknown() : t.sql();
    }

    /** The result of choosing among {@link #value}s of a type. */
    private Typed chosen(String sql, Type type) {
        return new Typed(type == Type.BOOL ? dialect.condition(sql) : sql, type);
    }

    private Typed caseWhen(Case c) {
        StringBuilder sb = new StringBuilder("CASE");
        Type type = Type.NULL;
        for (When w : c.whens()) {
            Typed cond = node(w.condition());
            need(cond, Type.BOOL, w.condition().pos(), "WHEN");
            Typed value = node(w.value());
            type = unify(type, value.type(), w.value().pos());
            sb.append(" WHEN ").append(condition(cond)).append(" THEN ").append(value(value));
        }
        Node otherwise = c.otherwise();
        if (otherwise != null) {
            Typed value = node(otherwise);
            type = unify(type, value.type(), otherwise.pos());
            sb.append(" ELSE ").append(value(value));
        }
        return chosen(sb.append(" END").toString(), type);
    }

    private Typed call(Call c) {
        List<Typed> a = new ArrayList<>();
        for (Node n : c.args()) {
            a.add(node(n));
        }
        String name = c.name();
        int pos = c.pos();
        return switch (name) {
            case "IF" -> {
                arity(c, 3, 3);
                need(a.get(0), Type.BOOL, pos, "IF 的条件");
                Type t = unify(a.get(1).type(), a.get(2).type(), pos);
                yield chosen(
                        "CASE WHEN "
                                + condition(a.get(0))
                                + " THEN "
                                + value(a.get(1))
                                + " ELSE "
                                + value(a.get(2))
                                + " END",
                        t);
            }
            case "ABS", "FLOOR", "CEIL" -> {
                arity(c, 1, 1);
                need(a.get(0), Type.NUMBER, pos, name);
                yield new Typed(dialect.numeric(name, a.get(0).sql()), Type.NUMBER);
            }
            case "ROUND" -> {
                arity(c, 1, 2);
                need(a.get(0), Type.NUMBER, pos, name);
                if (a.size() == 2 && !(c.args().get(1) instanceof CalcExpression.Num)) {
                    throw new CalcError(pos, "ROUND 的位数必须是数字常量");
                }
                yield new Typed(
                        dialect.round(a.get(0).sql(), a.size() == 2 ? a.get(1).sql() : "0"),
                        Type.NUMBER);
            }
            case "COALESCE", "GREATEST", "LEAST" -> {
                arity(c, 2, 10);
                Type t = Type.NULL;
                for (Typed x : a) {
                    t = unify(t, x.type(), pos);
                }
                List<String> values = a.stream().map(this::value).toList();
                yield chosen(
                        name.equals("COALESCE")
                                ? "COALESCE(" + CalcRenderer.joined(values) + ")"
                                : dialect.extreme(name, values),
                        t);
            }
            case "CONCAT" -> {
                arity(c, 2, 10);
                yield new Typed(concat(a), Type.TEXT);
            }
            case "UPPER", "LOWER", "TRIM" -> {
                arity(c, 1, 1);
                need(a.get(0), Type.TEXT, pos, name);
                yield new Typed(dialect.textFunction(name, a.get(0).sql()), Type.TEXT);
            }
            case "LENGTH" -> {
                arity(c, 1, 1);
                need(a.get(0), Type.TEXT, pos, name);
                yield new Typed(dialect.length(a.get(0).sql()), Type.NUMBER);
            }
            case "SUBSTR" -> {
                arity(c, 2, 3);
                need(a.get(0), Type.TEXT, pos, name);
                for (int i = 1; i < a.size(); i++) {
                    need(a.get(i), Type.NUMBER, pos, name);
                }
                yield new Typed(dialect.slice(name, sqls(a)), Type.TEXT);
            }
            case "LEFT", "RIGHT" -> {
                arity(c, 2, 2);
                need(a.get(0), Type.TEXT, pos, name);
                need(a.get(1), Type.NUMBER, pos, name);
                yield new Typed(dialect.slice(name, sqls(a)), Type.TEXT);
            }
            case "YEAR", "QUARTER", "MONTH", "DAY" -> {
                arity(c, 1, 1);
                need(a.get(0), Type.DATE, pos, name);
                yield new Typed(dialect.datePart(name, a.get(0).sql()), Type.NUMBER);
            }
            case "DATEDIFF" -> {
                arity(c, 2, 2);
                need(a.get(0), Type.DATE, pos, name);
                need(a.get(1), Type.DATE, pos, name);
                yield new Typed(dialect.dateDiff(a.get(0).sql(), a.get(1).sql()), Type.NUMBER);
            }
            default -> throw new CalcError(pos, "不支持的函数 " + name);
        };
    }

    private String concat(List<Typed> a) {
        List<String> parts = new ArrayList<>();
        for (Typed x : a) {
            parts.add(dialect.concatArgument(x.sql(), x.type()));
        }
        return dialect.concat(parts);
    }

    private String text(Typed t) {
        return dialect.text(t.type() == Type.BOOL ? dialect.flag(t.sql()) : t.sql(), t.type());
    }

    // ------------------------------------------------------------------ groups

    private Typed group(FieldSpec f, Calc calc) {
        String sourceKey = calc.source();
        if (sourceKey == null || sourceKey.isBlank()) {
            throw new CalcError(0, "分组字段「" + f.name() + "」缺少来源字段");
        }
        FieldSpec source =
                spec.field(sourceKey)
                        .orElseThrow(() -> new CalcError(0, "分组的来源字段 " + sourceKey + " 不存在"));
        refs.add(source.key());
        Typed s = field(source, false);
        if (calc.groups().isEmpty()) {
            throw new CalcError(0, "至少需要一个分组");
        }
        return "ranges".equals(calc.mode()) ? ranges(s, calc) : values(s, calc);
    }

    private Typed values(Typed s, Calc calc) {
        String source = s.type() == Type.BOOL ? dialect.flagText(s.sql()) : s.sql();
        if (s.type() == Type.NUMBER
                && calc.groups().stream()
                        .flatMap(g -> g.values().stream())
                        .anyMatch(CalcRenderer::fractional)) {
            source = dialect.number(source);
        }
        StringBuilder sb = new StringBuilder("CASE");
        for (Group g : calc.groups()) {
            if (g.values().isEmpty()) {
                continue;
            }
            StringJoiner in = new StringJoiner(", ", " WHEN " + source + " IN (", ")");
            for (String v : g.values()) {
                in.add(s.type() == Type.NUMBER ? number(v) : dialect.literal(v));
            }
            sb.append(in).append(" THEN ").append(dialect.literal(g.name()));
        }
        String other = calc.other();
        String rest;
        if (other != null) {
            rest = dialect.literal(other);
        } else {
            rest = s.type() == Type.TEXT ? s.sql() : text(s);
        }
        return new Typed(sb.append(" ELSE ").append(rest).append(" END").toString(), Type.TEXT);
    }

    private Typed ranges(Typed s, Calc calc) {
        if (s.type() != Type.NUMBER) {
            throw new CalcError(0, "按区间分组的来源字段必须是数字");
        }
        List<Double> breaks = calc.breaks();
        if (calc.groups().size() != breaks.size() + 1) {
            throw new CalcError(0, breaks.size() + " 个分界点需要 " + (breaks.size() + 1) + " 个组名");
        }
        StringBuilder sb = new StringBuilder("CASE WHEN " + s.sql() + " IS NULL THEN NULL");
        for (int i = 0; i < breaks.size(); i++) {
            sb.append(" WHEN ")
                    .append(dialect.number(s.sql()))
                    .append(" < ")
                    .append(
                            java.math.BigDecimal.valueOf(breaks.get(i))
                                    .stripTrailingZeros()
                                    .toPlainString())
                    .append(" THEN ")
                    .append(dialect.literal(calc.groups().get(i).name()));
        }
        sb.append(" ELSE ")
                .append(dialect.literal(calc.groups().get(breaks.size()).name()))
                .append(" END");
        return new Typed(sb.toString(), Type.TEXT);
    }

    private static String number(String v) {
        try {
            return new java.math.BigDecimal(v.strip()).toPlainString();
        } catch (NumberFormatException e) {
            throw new CalcError(0, "「" + v + "」不是数字，来源字段是数字时取值必须是数字");
        }
    }

    // ------------------------------------------------------------------ typing

    private static List<String> sqls(List<Typed> a) {
        return a.stream().map(Typed::sql).toList();
    }

    private static void arity(Call c, int min, int max) {
        int n = c.args().size();
        if (n < min || n > max) {
            String want = min == max ? String.valueOf(min) : min + "–" + max;
            throw new CalcError(c.pos(), c.name() + " 需要 " + want + " 个参数，实际 " + n + " 个");
        }
    }

    private static void need(Typed t, Type type, int pos, String what) {
        if (t.type() != type && t.type() != Type.NULL) {
            throw new CalcError(pos, what + " 需要" + type.label() + "，实际是" + t.type().label());
        }
    }

    private static void comparable(Typed l, Typed r, int pos, String op) {
        Type a = l.type();
        Type b = r.type();
        if (a == b || a == Type.NULL || b == Type.NULL) {
            return;
        }
        // A date compared with a text constant such as '2026-01-01'.
        if (a == Type.DATE && b == Type.TEXT || a == Type.TEXT && b == Type.DATE) {
            return;
        }
        throw new CalcError(pos, op + " 两边类型不同：" + a.label() + "与" + b.label());
    }

    private static Type unify(Type a, Type b, int pos) {
        if (a == Type.NULL) {
            return b;
        }
        if (b == Type.NULL || a == b) {
            return a;
        }
        throw new CalcError(pos, "各分支的结果类型不一致：" + a.label() + "与" + b.label());
    }
}
