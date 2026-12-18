package io.staffos.query.compile;

import java.util.ArrayList;
import java.util.List;

/**
 * SQL text with positional bind parameters kept in step. Values are never concatenated into the
 * text; only identifiers that passed validation are.
 */
final class Sql {
  private final StringBuilder text = new StringBuilder();
  private final List<Object> params = new ArrayList<>();

  Sql add(String s) {
    text.append(s);
    return this;
  }

  Sql param(Object value) {
    text.append('?');
    params.add(value);
    return this;
  }

  Sql add(Sql other) {
    text.append(other.text);
    params.addAll(other.params);
    return this;
  }

  boolean isEmpty() {
    return text.length() == 0;
  }

  String text() {
    return text.toString();
  }

  List<Object> params() {
    return List.copyOf(params);
  }
}
