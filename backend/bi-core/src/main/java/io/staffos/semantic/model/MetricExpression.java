package io.staffos.semantic.model;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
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
    Parser p = new Parser(tokens);
    p.expression();
    if (p.pos != tokens.size()) {
      throw new IllegalArgumentException("表达式在「" + tokens.get(p.pos) + "」处无法理解");
    }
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
    private int pos;

    Parser(List<String> tokens) {
      this.tokens = tokens;
    }

    void expression() {
      term();
      while (pos < tokens.size() && ("+".equals(peek()) || "-".equals(peek()))) {
        pos++;
        term();
      }
    }

    private void term() {
      factor();
      while (pos < tokens.size() && ("*".equals(peek()) || "/".equals(peek()))) {
        pos++;
        factor();
      }
    }

    private void factor() {
      if (pos >= tokens.size()) {
        throw new IllegalArgumentException("表达式不完整");
      }
      String t = tokens.get(pos++);
      if ("(".equals(t)) {
        expression();
        if (pos >= tokens.size() || !")".equals(tokens.get(pos))) {
          throw new IllegalArgumentException("括号不配对");
        }
        pos++;
      } else if ("-".equals(t)) {
        factor();
      } else if (!Character.isLetterOrDigit(t.charAt(0))) {
        throw new IllegalArgumentException("表达式在「" + t + "」处无法理解");
      }
    }

    private String peek() {
      return tokens.get(pos);
    }
  }
}
