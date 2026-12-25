package io.staffos.modeling;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/**
 * The expression language of calculated fields: literals, {@code [field]} references, arithmetic,
 * comparison, logic, {@code IN}, {@code IS NULL}, {@code CASE WHEN} and a fixed set of functions.
 * Parsing gives a syntax tree with the position of each node for error messages; it never produces
 * SQL (see {@link CalcSql}).
 */
public final class CalcExpression {
    /** Longest expression accepted. */
    public static final int MAX_LENGTH = 1000;

    /** Deepest nesting accepted. */
    public static final int MAX_DEPTH = 10;

    /** Aggregates are refused with a pointer to metrics. */
    static final Set<String> AGGREGATES =
            Set.of("SUM", "COUNT", "AVG", "MIN", "MAX", "COUNT_DISTINCT", "MEDIAN", "STDDEV");

    private CalcExpression() {}

    /** A problem in an expression, with the 1-based character position it was found at. */
    public static final class CalcError extends RuntimeException {
        private static final long serialVersionUID = 1L;
        private final int position;

        public CalcError(int position, String message) {
            super(message);
            this.position = position;
        }

        public int position() {
            return position;
        }

        /** The message with its position, as shown to the user. */
        public String describe() {
            return position > 0 ? "第 " + position + " 个字符：" + getMessage() : getMessage();
        }
    }

    /** A node of the syntax tree. */
    public sealed interface Node
            permits Num, Str, Bool, Null, Ref, Unary, Binary, IsNull, In, Call, Case {
        int pos();
    }

    public record Num(int pos, BigDecimal value) implements Node {}

    public record Str(int pos, String value) implements Node {}

    public record Bool(int pos, boolean value) implements Node {}

    public record Null(int pos) implements Node {}

    /** A field reference as written between brackets. */
    public record Ref(int pos, String name) implements Node {}

    /** {@code -x} or {@code NOT x}. */
    public record Unary(int pos, String op, Node operand) implements Node {}

    public record Binary(int pos, String op, Node left, Node right) implements Node {}

    public record IsNull(int pos, Node operand, boolean negated) implements Node {}

    public record In(int pos, Node operand, List<Node> values, boolean negated) implements Node {}

    public record Call(int pos, String name, List<Node> args) implements Node {}

    public record When(Node condition, Node value) {}

    public record Case(int pos, List<When> whens, @Nullable Node otherwise) implements Node {}

    // ------------------------------------------------------------------ parsing

    /** Parses an expression or throws {@link CalcError}. */
    public static Node parse(String text) {
        if (text == null || text.isBlank()) {
            throw new CalcError(0, "表达式不能为空");
        }
        if (text.length() > MAX_LENGTH) {
            throw new CalcError(0, "表达式最多 " + MAX_LENGTH + " 个字符");
        }
        Parser p = new Parser(tokens(text));
        Node n = p.or(0);
        Token t = p.peek();
        if (t.kind() != Kind.END) {
            throw new CalcError(t.pos(), "多余的「" + t.text() + "」");
        }
        return n;
    }

    enum Kind {
        NUM,
        STR,
        REF,
        WORD,
        OP,
        END
    }

    record Token(Kind kind, String text, int pos) {
        boolean is(String s) {
            return (kind == Kind.OP || kind == Kind.WORD) && text.equals(s);
        }
    }

    static List<Token> tokens(String s) {
        List<Token> out = new ArrayList<>();
        int i = 0;
        while (i < s.length()) {
            char c = s.charAt(i);
            if (Character.isWhitespace(c)) {
                i++;
            } else if (c == '[') {
                i = ref(s, i, out);
            } else if (c == '\'') {
                i = text(s, i, out);
            } else if (Character.isDigit(c)
                    || c == '.' && i + 1 < s.length() && Character.isDigit(s.charAt(i + 1))) {
                i = run(s, i, Kind.NUM, out);
            } else if (Character.isLetter(c) || c == '_') {
                i = run(s, i, Kind.WORD, out);
            } else {
                i = operator(s, i, out);
            }
        }
        out.add(new Token(Kind.END, "结尾", s.length() + 1));
        return out;
    }

    /** A {@code [field]} reference starting at {@code i}; returns where the next token starts. */
    private static int ref(String s, int i, List<Token> out) {
        int pos = i + 1;
        int end = s.indexOf(']', i + 1);
        if (end < 0) {
            throw new CalcError(pos, "字段引用缺少「]」");
        }
        String name = s.substring(i + 1, end).strip();
        if (name.isEmpty()) {
            throw new CalcError(pos, "字段引用为空");
        }
        out.add(new Token(Kind.REF, name, pos));
        return end + 1;
    }

    /** A quoted text, {@code ''} standing for one quote. */
    private static int text(String s, int i, List<Token> out) {
        int pos = i + 1;
        StringBuilder sb = new StringBuilder();
        int j = i + 1;
        while (true) {
            if (j >= s.length()) {
                throw new CalcError(pos, "文本缺少结尾的单引号");
            }
            char d = s.charAt(j);
            if (d == '\'') {
                if (j + 1 < s.length() && s.charAt(j + 1) == '\'') {
                    sb.append('\'');
                    j += 2;
                    continue;
                }
                break;
            }
            sb.append(d);
            j++;
        }
        out.add(new Token(Kind.STR, sb.toString(), pos));
        return j + 1;
    }

    /** A number (digits and dots) or a word (letters, digits, underscores; upper-cased). */
    private static int run(String s, int i, Kind kind, List<Token> out) {
        int j = i;
        while (j < s.length() && part(s.charAt(j), kind)) {
            j++;
        }
        String t = s.substring(i, j);
        out.add(new Token(kind, kind == Kind.WORD ? t.toUpperCase(Locale.ROOT) : t, i + 1));
        return j;
    }

    private static boolean part(char c, Kind kind) {
        return kind == Kind.NUM
                ? Character.isDigit(c) || c == '.'
                : Character.isLetterOrDigit(c) || c == '_';
    }

    private static int operator(String s, int i, List<Token> out) {
        char c = s.charAt(i);
        int pos = i + 1;
        String two = i + 1 < s.length() ? s.substring(i, i + 2) : "";
        if (two.equals("<=") || two.equals(">=") || two.equals("<>") || two.equals("!=")) {
            out.add(new Token(Kind.OP, two.equals("!=") ? "<>" : two, pos));
            return i + 2;
        }
        if ("+-*/%=<>(),".indexOf(c) >= 0) {
            out.add(new Token(Kind.OP, String.valueOf(c), pos));
            return i + 1;
        }
        throw new CalcError(pos, "无法识别的字符「" + c + "」");
    }

    private static final class Parser {
        private final List<Token> tokens;
        private int at;

        Parser(List<Token> tokens) {
            this.tokens = tokens;
        }

        Token peek() {
            return tokens.get(at);
        }

        Token next() {
            return tokens.get(at++);
        }

        boolean accept(String s) {
            if (peek().is(s)) {
                at++;
                return true;
            }
            return false;
        }

        Token expect(String s) {
            Token t = next();
            if (!t.is(s)) {
                throw new CalcError(t.pos(), "这里应为「" + s + "」，实际是「" + t.text() + "」");
            }
            return t;
        }

        static void depth(int depth, int pos) {
            if (depth > MAX_DEPTH) {
                throw new CalcError(pos, "嵌套超过 " + MAX_DEPTH + " 层");
            }
        }

        Node or(int depth) {
            depth(depth, peek().pos());
            Node left = and(depth);
            while (peek().is("OR")) {
                Token t = next();
                left = new Binary(t.pos(), "OR", left, and(depth));
            }
            return left;
        }

        Node and(int depth) {
            Node left = not(depth);
            while (peek().is("AND")) {
                Token t = next();
                left = new Binary(t.pos(), "AND", left, not(depth));
            }
            return left;
        }

        Node not(int depth) {
            if (peek().is("NOT")) {
                Token t = next();
                return new Unary(t.pos(), "NOT", not(depth + 1));
            }
            return comparison(depth);
        }

        Node comparison(int depth) {
            Node left = additive(depth);
            Token t = peek();
            if (t.kind() == Kind.OP && Set.of("=", "<>", "<", "<=", ">", ">=").contains(t.text())) {
                next();
                return new Binary(t.pos(), t.text(), left, additive(depth));
            }
            if (t.is("IS")) {
                next();
                boolean negated = accept("NOT");
                expect("NULL");
                return new IsNull(t.pos(), left, negated);
            }
            boolean negated = false;
            if (t.is("NOT") && tokens.get(at + 1).is("IN")) {
                next();
                negated = true;
            }
            if (peek().is("IN")) {
                Token in = next();
                expect("(");
                List<Node> values = new ArrayList<>();
                do {
                    values.add(additive(depth + 1));
                } while (accept(","));
                expect(")");
                return new In(in.pos(), left, values, negated);
            }
            return left;
        }

        Node additive(int depth) {
            Node left = multiplicative(depth);
            while (peek().is("+") || peek().is("-")) {
                Token t = next();
                left = new Binary(t.pos(), t.text(), left, multiplicative(depth));
            }
            return left;
        }

        Node multiplicative(int depth) {
            Node left = unary(depth);
            while (peek().is("*") || peek().is("/") || peek().is("%")) {
                Token t = next();
                left = new Binary(t.pos(), t.text(), left, unary(depth));
            }
            return left;
        }

        Node unary(int depth) {
            if (peek().is("-")) {
                Token t = next();
                return new Unary(t.pos(), "-", unary(depth + 1));
            }
            if (peek().is("+")) {
                next();
                return unary(depth + 1);
            }
            return primary(depth);
        }

        Node primary(int depth) {
            Token t = next();
            switch (t.kind()) {
                case NUM -> {
                    try {
                        return new Num(t.pos(), new BigDecimal(t.text()));
                    } catch (NumberFormatException e) {
                        throw new CalcError(t.pos(), "数字「" + t.text() + "」写法不对");
                    }
                }
                case STR -> {
                    return new Str(t.pos(), t.text());
                }
                case REF -> {
                    return new Ref(t.pos(), t.text());
                }
                case OP -> {
                    if (t.text().equals("(")) {
                        Node inner = or(depth + 1);
                        expect(")");
                        return inner;
                    }
                    throw new CalcError(t.pos(), "这里缺少值，遇到了「" + t.text() + "」");
                }
                case WORD -> {
                    return word(t, depth);
                }
                default -> throw new CalcError(t.pos(), "表达式不完整");
            }
        }

        Node word(Token t, int depth) {
            switch (t.text()) {
                case "TRUE" -> {
                    return new Bool(t.pos(), true);
                }
                case "FALSE" -> {
                    return new Bool(t.pos(), false);
                }
                case "NULL" -> {
                    return new Null(t.pos());
                }
                case "CASE" -> {
                    return caseWhen(t, depth + 1);
                }
                default -> {
                    if (!peek().is("(")) {
                        throw new CalcError(
                                t.pos(), "不认识「" + t.text() + "」：字段请写在方括号里，如 [支付金额]，文本请用单引号");
                    }
                    if (AGGREGATES.contains(t.text())) {
                        throw new CalcError(t.pos(), "不能用 " + t.text() + "：计算字段按行计算，聚合请新建指标");
                    }
                    next();
                    List<Node> args = new ArrayList<>();
                    if (!peek().is(")")) {
                        do {
                            args.add(or(depth + 1));
                        } while (accept(","));
                    }
                    expect(")");
                    return new Call(t.pos(), t.text(), args);
                }
            }
        }

        Node caseWhen(Token start, int depth) {
            depth(depth, start.pos());
            List<When> whens = new ArrayList<>();
            while (accept("WHEN")) {
                Node condition = or(depth + 1);
                expect("THEN");
                whens.add(new When(condition, or(depth + 1)));
            }
            if (whens.isEmpty()) {
                throw new CalcError(start.pos(), "CASE 至少需要一个 WHEN … THEN …");
            }
            Node otherwise = accept("ELSE") ? or(depth + 1) : null;
            expect("END");
            return new Case(start.pos(), whens, otherwise);
        }
    }
}
