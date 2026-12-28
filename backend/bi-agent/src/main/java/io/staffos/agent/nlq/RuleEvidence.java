package io.staffos.agent.nlq;

import io.staffos.agent.nlq.ParsedRequest.Condition;
import io.staffos.agent.nlq.ParsedRequest.Group;
import io.staffos.agent.nlq.ParsedRequest.Language;
import io.staffos.agent.nlq.ParsedRequest.Measure;
import io.staffos.agent.nlq.ParsedRequest.Period;
import io.staffos.agent.nlq.ParsedRequest.Problem;
import io.staffos.agent.nlq.ParsedRequest.Requirement;
import io.staffos.agent.nlq.ParsedRequest.Span;
import io.staffos.common.Scope;
import io.staffos.query.protocol.TimeSpec.TimeRange;
import io.staffos.semantic.model.SemanticModel;
import io.staffos.semantic.service.SemanticSearch;
import io.staffos.semantic.service.SemanticSearch.Hit;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/** 只读适配已有目录命中与时间规则，不调用解析器、模型和取数服务。 */
public final class RuleEvidence {
    private static final Pattern NO_EXECUTE =
            Pattern.compile(
                    "(?:不要|不用|无需|别)(?:再)?(?:查|取数|执行|统计|分析)|只(?:解释|介绍|看口径)|(?i)(?<![a-z])(?:do"
                            + " not|don't|don’t|never|explain|define)(?![a-z])");
    private static final Pattern EN_TIME =
            Pattern.compile("(?i)(?<![a-z0-9_])(?:last|previous) (month|week)(?![a-z0-9_])");
    private static final Pattern MARKER = Pattern.compile("(?i)(?:(?<![a-z0-9_])by |按照?|各|每个) *$");
    private static final Pattern RESIDUAL =
            Pattern.compile(
                    "(?i)(?<![a-z0-9_])(?:show|please|me|the|for|in|of)(?![a-z0-9_])|请问|请|看看|查看|看|的|统计|多少|["
                        + " ,，。?？]");
    private static final Pattern REMAINING = Pattern.compile("[^ ]+");

    private final NormalizedText normalized;
    private final StringBuilder rest;
    private final List<Requirement> requirements = new ArrayList<>();
    private final Set<Problem> problems = EnumSet.noneOf(Problem.class);

    private RuleEvidence(String question) {
        normalized = NormalizedText.of(question);
        rest = new StringBuilder(normalized.text());
    }

    public static ParsedRequest read(
            String question, SemanticModel limited, Scope scope, List<String> datasets, Day today) {
        var model = limited.forTenant(scope.tenant());
        var source =
                new ParsedRequest.SourceScope(
                        scope.tenant(),
                        scope.permissionFingerprint(),
                        model.version(),
                        datasets,
                        today.date());
        if (question.length() > 512) {
            return new ParsedRequest(
                    source,
                    Language.UNKNOWN,
                    question.length(),
                    List.of(),
                    List.of(),
                    Set.of(Problem.TOO_LONG));
        }
        var input = new RuleEvidence(question);
        if (NO_EXECUTE.matcher(input.normalized.text()).find()) {
            input.problems.add(Problem.NO_EXECUTE);
        }
        try {
            input.time(today);
        } catch (IllegalArgumentException | java.time.DateTimeException invalidTime) {
            // 原解析器无法表达的日期仍保留未解释的原文，不能按无时间要求处理。
            input.problems.add(Problem.UNBOUND);
        }
        input.mentions(model, scope, datasets);
        input.checkCardinality();
        return input.finish(source);
    }

    private void time(Day today) {
        var text = normalized.text();
        var english = EN_TIME.matcher(text);
        while (english.find()) {
            String name = "week".equalsIgnoreCase(english.group(1)) ? "last_week" : "last_month";
            requirements.add(
                    new Period(
                            take(english.start(), english.end()), TimeRange.relative(name, null)));
        }
        var range = TimePhrases.range(text, today);
        if (range != null && range.known()) {
            int start = text.indexOf(range.label());
            if (start < 0 || range.label().isBlank()) {
                problems.add(Problem.UNBOUND);
                return;
            }
            var dates = range.dates();
            var value =
                    dates == null ? TimeRange.relative(range.relative(), range.n()) : dates.range();
            requirements.add(new Period(take(start, start + range.label().length()), value));
        }
    }

    private void mentions(SemanticModel model, Scope scope, List<String> datasets) {
        String text = normalized.text();
        for (var hit : new SemanticSearch().mentions(model, text, scope)) {
            var words =
                    Pattern.compile(Pattern.quote(hit.matchedText()), Pattern.CASE_INSENSITIVE)
                            .matcher(text);
            while (words.find()) {
                int start = words.start();
                int end = words.end();
                if (insideWord(text, start) || insideWord(text, end)) {
                    continue;
                }
                if (hit.kind() == SemanticSearch.Kind.METRIC) {
                    var metric = model.metric(hit.key()).orElseThrow();
                    if (!SemanticSearch.queryable(model, metric, scope)
                            || metric.defaultCaliber() == null
                            || !datasets.isEmpty()
                                    && !datasets.containsAll(model.datasetsOf(hit.key()))) {
                        problems.add(Problem.UNBOUND);
                        continue;
                    }
                    requirements.add(
                            new Measure(take(start, end), hit.key(), metric.defaultCaliber()));
                } else if (available(model, scope, datasets, hit.key())) {
                    dimension(hit, start, end);
                } else {
                    problems.add(Problem.UNBOUND);
                }
            }
        }
    }

    private static boolean available(
            SemanticModel model, Scope scope, List<String> datasets, String dimension) {
        return model.datasets().stream()
                .filter(ds -> datasets.isEmpty() || datasets.contains(ds.key()))
                .filter(ds -> SemanticSearch.visible(model, ds.domain(), scope))
                .flatMap(ds -> ds.fields().stream())
                .anyMatch(field ->
                        dimension.equals(field.dimension())
                                && field.sensitivity() <= scope.clearance());
    }

    private void dimension(Hit hit, int start, int end) {
        if (hit.kind() == SemanticSearch.Kind.DIMENSION_VALUE) {
            requirements.add(new Condition(take(start, end), hit.key(), hit.value()));
            return;
        }
        var marker = MARKER.matcher(normalized.text().substring(0, start));
        if (!marker.find()) {
            problems.add(Problem.UNBOUND);
            return;
        }
        int last = marker.end();
        while (normalized.text().charAt(last - 1) == ' ') {
            last--;
        }
        requirements.add(new Group(take(start, end), take(marker.start(), last), hit.key()));
    }

    private static boolean insideWord(String text, int i) {
        return i > 0 && i < text.length() && word(text.charAt(i - 1)) && word(text.charAt(i));
    }

    private static boolean word(char ch) {
        return ch < 128 && (ch == '_' || Character.isLetterOrDigit(ch));
    }

    private Span take(int start, int end) {
        if (!rest.substring(start, end).equals(normalized.text().substring(start, end))) {
            problems.add(Problem.AMBIGUOUS);
        }
        Conditions.blank(rest, start, end);
        return normalized.span(start, end);
    }

    private void checkCardinality() {
        long measures = requirements.stream().filter(Measure.class::isInstance).count();
        long periods = requirements.stream().filter(Period.class::isInstance).count();
        if (measures == 0) {
            problems.add(Problem.MISSING_METRIC);
        }
        if (periods == 0) {
            problems.add(Problem.MISSING_TIME);
        }
        if (measures > 1
                || periods > 1
                || requirements.stream().filter(Group.class::isInstance).count() > 1) {
            problems.add(Problem.AMBIGUOUS);
        }
    }

    private ParsedRequest finish(ParsedRequest.SourceScope source) {
        var ignored = RESIDUAL.matcher(rest.toString());
        while (ignored.find()) {
            Conditions.blank(rest, ignored.start(), ignored.end());
        }
        var remaining = REMAINING.matcher(rest);
        var unresolved = new ArrayList<Span>();
        while (remaining.find()) {
            unresolved.add(normalized.span(remaining.start(), remaining.end()));
            problems.add(Problem.UNCOVERED);
        }
        String text = normalized.text();
        boolean han =
                text.codePoints()
                        .anyMatch(
                                c -> Character.UnicodeScript.of(c) == Character.UnicodeScript.HAN);
        boolean latin =
                text.codePoints()
                        .anyMatch(c ->
                                Character.UnicodeScript.of(c) == Character.UnicodeScript.LATIN);
        Language language =
                han ? latin ? Language.MIXED : Language.ZH : latin ? Language.EN : Language.UNKNOWN;
        return new ParsedRequest(
                source,
                language,
                normalized.boundaries().getLast(),
                requirements,
                unresolved,
                problems);
    }
}
