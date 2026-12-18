package io.staffos.agent.route;

import io.staffos.skill.Skill;
import io.staffos.skill.SkillRegistry;
import java.util.List;
import java.util.Locale;

/**
 * Routes a message by the keyword lists of the {@code data-intent-router} meta skill. Only the
 * user's own words are looked at, never earlier answers.
 */
public final class IntentRouter {
  private final List<String> analysis;
  private final List<String> report;

  public IntentRouter(SkillRegistry skills) {
    Skill router =
        skills
            .skill("data-intent-router")
            .orElseThrow(() -> new IllegalStateException("data-intent-router skill is missing"));
    this.analysis = words(router.variables().get("analysis_keywords"));
    this.report = words(router.variables().get("report_keywords"));
  }

  private static List<String> words(Object value) {
    if (value instanceof List<?> l) {
      return l.stream().map(o -> String.valueOf(o).toLowerCase(Locale.ROOT)).toList();
    }
    return List.of();
  }

  public Intent route(String message) {
    String m = message.toLowerCase(Locale.ROOT);
    if (report.stream().anyMatch(m::contains)) {
      return Intent.REPORT;
    }
    if (analysis.stream().anyMatch(m::contains)) {
      return Intent.ANALYSIS;
    }
    return Intent.QUERY;
  }
}
