package io.staffos.query.compile;

import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Compiles a derived expression ({@code gmv / order_cnt * 100}) to SQL over the merged metric
 * columns. Only numbers, the query's metrics, + - * / and parentheses are allowed, so nothing from
 * the expression reaches SQL unchecked. Division is guarded with NULLIF.
 */
final class ExpressionCompiler {
    private final List<String> tokens;
    private final Map<String, String> metrics;
    private final String table;
    private int pos;

    ExpressionCompiler(String expr, Map<String, String> metrics, String table) {
        this.tokens = tokenize(expr);
        this.metrics = metrics;
        this.table = table;
    }

    /** 仅在表达式已通过编译后读取绑定的指标列。 */
    List<String> inputs() {
        return tokens.stream().filter(metrics::containsKey).map(metrics::get).distinct().toList();
    }

    String compile() {
        String sql = expression();
        if (pos != tokens.size()) {
            throw error("unexpected '" + tokens.get(pos) + "'");
        }
        return "(" + sql + ")";
    }

    private String expression() {
        String left = term();
        while (pos < tokens.size() && ("+".equals(peek()) || "-".equals(peek()))) {
            String op = tokens.get(pos++);
            left = left + " " + op + " " + term();
        }
        return left;
    }

    private String term() {
        String left = factor();
        while (pos < tokens.size() && ("*".equals(peek()) || "/".equals(peek()))) {
            String op = tokens.get(pos++);
            String right = factor();
            left =
                    "/".equals(op)
                            ? String.format("(%s / NULLIF(%s, 0))", left, right)
                            : left.concat(" * ").concat(right);
        }
        return left;
    }

    private String factor() {
        if (pos >= tokens.size()) {
            throw error("unexpected end");
        }
        String t = tokens.get(pos++);
        if ("(".equals(t)) {
            String inner = expression();
            if (pos >= tokens.size() || !")".equals(tokens.get(pos++))) {
                throw error("missing ')'");
            }
            return "(" + inner + ")";
        }
        if ("-".equals(t)) {
            return "-" + factor();
        }
        if (Character.isDigit(t.charAt(0))) {
            return t;
        }
        String column = metrics.get(t);
        if (column == null) {
            throw error("'" + t + "' is not a metric of this query");
        }
        return table + "." + column;
    }

    private String peek() {
        return tokens.get(pos);
    }

    private static List<String> tokenize(String expr) {
        List<String> out = new ArrayList<>();
        int i = 0;
        while (i < expr.length()) {
            char c = expr.charAt(i);
            if (Character.isWhitespace(c)) {
                i++;
            } else if ("+-*/()".indexOf(c) >= 0) {
                out.add(String.valueOf(c));
                i++;
            } else if (Character.isDigit(c)) {
                int j = i;
                while (j < expr.length()
                        && (Character.isDigit(expr.charAt(j)) || expr.charAt(j) == '.')) {
                    j++;
                }
                out.add(expr.substring(i, j));
                i = j;
            } else if (Character.isLetter(c) || c == '_') {
                int j = i;
                while (j < expr.length()
                        && (Character.isLetterOrDigit(expr.charAt(j)) || expr.charAt(j) == '_')) {
                    j++;
                }
                out.add(expr.substring(i, j));
                i = j;
            } else {
                throw new BiException(
                        ErrorCode.INVALID_QUERY, "derived: character '" + c + "' is not allowed");
            }
        }
        if (out.isEmpty()) {
            throw new BiException(ErrorCode.INVALID_QUERY, "derived: empty expression");
        }
        return out;
    }

    private static BiException error(String message) {
        return new BiException(ErrorCode.INVALID_QUERY, "derived: " + message);
    }
}
