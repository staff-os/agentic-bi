package io.staffos.datasource;

import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/** What a database type holds, whatever each database calls it. */
public enum ColumnKind {
  TEXT,
  INTEGER,
  NUMBER,
  DATE,
  TIMESTAMP,
  BOOLEAN,
  OTHER;

  private record Rule(Pattern type, ColumnKind kind) {}

  /** Read in order: "INTERVAL" and "POINT" contain "INT" but hold no integers. */
  private static final List<Rule> RULES =
      List.of(
          new Rule(Pattern.compile(".*(CHAR|TEXT|STRING).*|ENUM.*"), TEXT),
          new Rule(Pattern.compile("(TIMESTAMP|DATETIME).*"), TIMESTAMP),
          new Rule(Pattern.compile("DATE.*"), DATE),
          new Rule(Pattern.compile("BOOL.*|BIT"), BOOLEAN),
          new Rule(Pattern.compile("INTERVAL.*|.*POINT.*"), OTHER),
          new Rule(Pattern.compile(".*(INT|SERIAL).*"), INTEGER),
          new Rule(Pattern.compile("(DECIMAL|NUMERIC|NUMBER|DOUBLE|FLOAT|REAL|MONEY).*"), NUMBER));

  public static ColumnKind of(String dataType) {
    String t = dataType.strip().toUpperCase(Locale.ROOT);
    for (String wrapper : List.of("LOWCARDINALITY(", "NULLABLE(")) {
      if (t.startsWith(wrapper)) {
        t = t.substring(wrapper.length());
      }
    }
    for (Rule r : RULES) {
      if (r.type().matcher(t).matches()) {
        return r.kind();
      }
    }
    return OTHER;
  }

  /** Whether two type names hold different things, so that filters and sums may break. */
  public static boolean differs(String before, String after) {
    ColumnKind a = of(before);
    return a != of(after) || (a == OTHER && !before.equalsIgnoreCase(after));
  }
}
