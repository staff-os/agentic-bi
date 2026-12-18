package io.staffos.agent.route;

/** What the user wants. */
public enum Intent {
  /** A number or a table: fast path. */
  QUERY,
  /** Why something happened: plan, confirm, execute, review. */
  ANALYSIS,
  /** A periodic report: scenario skill, reviewed before delivery. */
  REPORT
}
