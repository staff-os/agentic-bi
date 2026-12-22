package io.staffos.agent.route;

import io.staffos.skill.Skill;
import io.staffos.skill.SkillRegistry;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Routes a message by the keyword lists of the {@code data-intent-router} meta skill. Only the
 * user's own words are looked at, never earlier answers.
 */
public final class IntentRouter {
  private static final Pattern PICKS =
      Pattern.compile(
          "(?:上涨|下滑|下跌|暴跌|波动)了?[^，,。的]{0,5}[0-9.]+\\s*(?:[%％]|个?百分点)"
              + "|(?:环比|同比)(?:上涨|下滑|下跌)了?的");
  private static final Pattern WHY = Pattern.compile("为什么|为何|原因|归因|怎么回事|诊断|异常|分析");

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

  /** 「环比上涨超过10%的省份」是在筛选分组，不是在问原因。 */
  private static boolean picksByChange(String m) {
    return PICKS.matcher(m).find() && !WHY.matcher(m).find();
  }

  public Intent route(String message) {
    String m = message.toLowerCase(Locale.ROOT);
    if (report.stream().anyMatch(m::contains)) {
      return Intent.REPORT;
    }
    if (analysis.stream().anyMatch(m::contains) && !picksByChange(m)) {
      return Intent.ANALYSIS;
    }
    return Intent.QUERY;
  }
}
