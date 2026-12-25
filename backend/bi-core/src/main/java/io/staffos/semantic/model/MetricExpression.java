package io.staffos.semantic.model;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The arithmetic of a composite metric: numbers, metric keys, {@code + - * /} and parentheses. This
 * class only checks the shape and lists the metrics used; the query engine compiles it to SQL.
 */
public final class MetricExpression {
    /** Most metrics one composite may use. */
    public static final int MAX_METRICS = 5;

    private static final Pattern TOKEN =
            Pattern.compile("\\s*(?:(\\d+(?:\\.\\d+)?)|([a-z][a-z0-9_]*)|([-+*/()]))");

    private MetricExpression() {}

    /**
     * The metric keys an expression uses, in order of first use.
     *
     * @throws IllegalArgumentException if the expression is not well formed
     */
    public static List<String> metrics(String expression) {
        List<String> tokens = tokens(expression);
        new Parser(tokens, Map.of()).parse();
        Set<String> out = new LinkedHashSet<>();
        for (String t : tokens) {
            if (Character.isLetter(t.charAt(0))) {
                out.add(t);
            }
        }
        if (out.isEmpty()) {
            throw new IllegalArgumentException("表达式至少要用到一个指标");
        }
        return List.copyOf(out);
    }

    /** 用给定的指标值计算表达式，除数为 0 时返回 NaN 或无穷大，由调用方判断是否可用。 */
    public static double evaluate(String expression, Map<String, Double> values) {
        for (String key : metrics(expression)) {
            if (!values.containsKey(key)) {
                throw new IllegalArgumentException("缺少指标 " + key + " 的值");
            }
        }
        return new Parser(tokens(expression), values).parse();
    }

    private static List<String> tokens(String expression) {
        List<String> out = new ArrayList<>();
        String s = expression.strip();
        if (s.isEmpty()) {
            throw new IllegalArgumentException("表达式不能为空");
        }
        Matcher m = TOKEN.matcher(s);
        int at = 0;
        while (at < s.length()) {
            if (!m.find(at) || m.start() != at) {
                throw new IllegalArgumentException("表达式只能包含数字、指标标识、+ - * / 和括号");
            }
            for (int g = 1; g <= 3; g++) {
                String t = m.group(g);
                if (t != null) {
                    out.add(t);
                }
            }
            at = m.end();
            while (at < s.length() && Character.isWhitespace(s.charAt(at))) {
                at++;
            }
        }
        return out;
    }

    /**
     * Recursive descent over expression := term (('+'|'-') term)*, term := factor (('*'|'/')
     * factor)*.
     */
    private static final class Parser {
        private final List<String> tokens;
        private final Map<String, Double> values;
        private int pos;

        Parser(List<String> tokens, Map<String, Double> values) {
            this.tokens = tokens;
            this.values = values;
        }

        double parse() {
            double value = expression();
            if (pos != tokens.size()) {
                throw new IllegalArgumentException("表达式在「" + tokens.get(pos) + "」处无法理解");
            }
            return value;
        }

        private double expression() {
            double left = term();
            while (pos < tokens.size() && ("+".equals(peek()) || "-".equals(peek()))) {
                boolean plus = "+".equals(tokens.get(pos++));
                double right = term();
                left = plus ? left + right : left - right;
            }
            return left;
        }

        private double term() {
            double left = factor();
            while (pos < tokens.size() && ("*".equals(peek()) || "/".equals(peek()))) {
                boolean times = "*".equals(tokens.get(pos++));
                double right = factor();
                left = times ? left * right : left / right;
            }
            return left;
        }

        private double factor() {
            if (pos >= tokens.size()) {
                throw new IllegalArgumentException("表达式不完整");
            }
            String t = tokens.get(pos++);
            if ("(".equals(t)) {
                double inner = expression();
                if (pos >= tokens.size() || !")".equals(tokens.get(pos))) {
                    throw new IllegalArgumentException("括号不配对");
                }
                pos++;
                return inner;
            }
            if ("-".equals(t)) {
                return -factor();
            }
            if (!Character.isLetterOrDigit(t.charAt(0))) {
                throw new IllegalArgumentException("表达式在「" + t + "」处无法理解");
            }
            return Character.isDigit(t.charAt(0))
                    ? Double.parseDouble(t)
                    : values.getOrDefault(t, Double.NaN);
        }

        private String peek() {
            return tokens.get(pos);
        }
    }
}
