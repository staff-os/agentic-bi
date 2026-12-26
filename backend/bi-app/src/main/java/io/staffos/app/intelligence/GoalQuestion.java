package io.staffos.app.intelligence;

import io.staffos.app.intelligence.GoalDirectory.VisibleGoal;
import io.staffos.app.intelligence.GoalProgressService.GoalSelector;
import io.staffos.app.intelligence.GoalProgressService.ProgressRequest;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;

/** 只将完整、唯一匹配的目标问题交给进度服务。未知的限定和第二个业务要求必须保留。 */
final class GoalQuestion {
    private static final Pattern MONTH =
            Pattern.compile("上个月|上月|本月|这个月|当月|本季度|(?:(\\d{4})年)?(1[0-2]|0?[1-9])月");
    private static final Pattern INTENT = Pattern.compile("目标|预算|原计划|现行计划|调整后计划|最新计划|达成率|完成率");
    private static final GoalSelector CURRENT = new GoalSelector("CURRENT", null);
    private static final GoalSelector ORIGINAL = new GoalSelector("ORIGINAL", null);

    private GoalQuestion() {}

    static boolean matches(String question) {
        return INTENT.matcher(question).find();
    }

    static @Nullable ProgressRequest select(
            String question, LocalDate today, List<VisibleGoal> candidates) {
        if (question.length() > 160) {
            return null;
        }
        String body = question.toLowerCase(Locale.ROOT).replaceAll("[\\s，,。？?]", "");
        var time = MONTH.matcher(body);
        if (!time.find() || time.group().equals("本季度")) {
            return null;
        }
        var month = YearMonth.from(today);
        if (time.group(2) != null) {
            month =
                    YearMonth.of(
                            time.group(1) == null
                                    ? today.getYear()
                                    : Integer.parseInt(time.group(1)),
                            Integer.parseInt(time.group(2)));
        } else if (time.group().startsWith("上")) {
            month = month.minusMonths(1);
        }
        body = time.replaceFirst("");
        if (MONTH.matcher(body).find()) {
            return null;
        }
        LocalDate day = null;
        if (body.contains("截至昨天") || body.contains("截止昨天")) {
            day = today.minusDays(1);
            if (!YearMonth.from(day).equals(month)) {
                return null;
            }
            body = body.replaceFirst("截[至止]昨天", "");
        }
        var selectors = versions(body);
        var found = new LinkedHashSet<ProgressRequest>();
        for (var goal : candidates) {
            if (!goal.month().equals(month.toString())) {
                continue;
            }
            var terms =
                    Stream.concat(
                                    Stream.of(
                                            goal.metricName(),
                                            goal.metricKey(),
                                            goal.metricName()
                                                    .replaceFirst("(?<=.{2})(金额|总额)$", "")),
                                    goal.metricSynonyms().stream())
                            .filter(s -> !s.isBlank())
                            .map(s -> s.toLowerCase(Locale.ROOT))
                            .distinct()
                            .toList();
            for (var term : terms) {
                if (!body.contains(term)) {
                    continue;
                }
                String rest = body.replaceFirst(Pattern.quote(term), "");
                for (var org : goal.orgIds()) {
                    String key = org.toLowerCase(Locale.ROOT);
                    if (rest.contains(key) && complete(rest.replaceFirst(Pattern.quote(key), ""))) {
                        found.add(new ProgressRequest(goal.planId(), org, day, null, selectors));
                    }
                }
            }
        }
        return found.size() == 1 ? found.iterator().next() : null;
    }

    private static List<GoalSelector> versions(String text) {
        if (!text.matches(".*(?:原计划|原目标|最初目标|原版|调整前).*")) {
            return List.of(CURRENT);
        }
        if (text.matches(".*(?:现行|最新|调整后|新版|当前目标).*")) {
            return List.of(ORIGINAL, CURRENT);
        }
        return List.of(ORIGINAL);
    }

    private static boolean complete(String rest) {
        return rest.matches(
                "(?:请问|请|帮我|查看|查询|一下|对比|比较|按|分别|原计划|原目标|原版|最初目标|当前|现行|最新|新版|调整前|调整后|计划|目标|预算|还差|差距|缺口|差额|差|达成率|完成率|达成|完成|进度|情况|如何|怎么样|多少钱|多少|元|了|的|有|是|离|距|和|与|及|看|算|到|还|剩余|实现|相比|实绩|实际|已)++");
    }
}
