package io.staffos.query;

import io.staffos.query.protocol.QueryParser;
import io.staffos.query.protocol.SemanticQuery;

/** Test helper: parses sq/1 JSON written with single quotes. */
final class Q {
  private static final QueryParser PARSER = new QueryParser();

  private Q() {}

  static SemanticQuery of(String singleQuoted) {
    return PARSER.parse(json(singleQuoted));
  }

  static String json(String singleQuoted) {
    String body = singleQuoted.replace('\'', '"');
    return "{\"version\":\"sq/1\"," + body.substring(1);
  }
}
