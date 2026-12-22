package io.staffos.query.result;

import io.staffos.semantic.model.UsageRule;

/**
 * What a tenant wants the reader of a result to know.
 *
 * @param level how strongly it is said
 * @param text the words
 */
public record UsageNote(UsageRule.Level level, String text) {
  /** Whether it belongs next to the figures wherever they are taken. */
  public boolean warns() {
    return level == UsageRule.Level.WARN;
  }
}
