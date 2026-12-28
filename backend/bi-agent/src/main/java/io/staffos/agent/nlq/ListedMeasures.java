package io.staffos.agent.nlq;

import io.staffos.query.protocol.SemanticQuery;
import io.staffos.query.protocol.TimeSpec;
import io.staffos.semantic.model.Dimension;
import io.staffos.semantic.model.Metric;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/** 同一目录的并列输出与明确相除。分组、操作数顺序和结果单位分别核实。 */
record ListedMeasures(CatalogRequest request) {
    private static final Pattern COLUMNS =
            Pattern.compile(
                    "^(.{1,25}?)(?:以及|与|和|、)(.{1,25}?)(?:对照|并列显示|分别列出|都要|(?:二|两|2)(?:列|项)(?:都要|都列出|一起显示))$");
    private static final Pattern QUOTIENT =
            Pattern.compile(
                    "^(?:计算|求|按|用)?(.{1,18}?(?:比率|率|比值|均值))[，,](?:即|用|按)?(.{2,25}?)(?:除以|÷)(.{2,25})$");
    private static final Pattern RECAP =
            Pattern.compile(
                    "^每一?(.{1,16}?)(?:平均|分摊|均摊|对应|平摊)(?:承担|花费|消耗|分得|收取)?(?:多少|几)(.{2,26}?)[，,](?:即|按|用)?(.{2,28}?)(?:除以|÷)(.{2,24})$");

    ParseOutcome.@Nullable Understood read(String text) {
        var allocation = RECAP.matcher(text);
        if (allocation.matches()) {
            return recap(allocation);
        }
        if (!text.matches(".*(?:对照|除以|÷|并列显示|分别列出|都要|都列出|一起显示)$|.*(?:除以|÷).+")) {
            return null;
        }
        var group = Pattern.compile("^(?:每个?|各个?|按照?)(.+)$").matcher(text);
        Dimension dim = null;
        String body = text;
        if (group.matches()) {
            String terms = group.group(1);
            var possible =
                    request.source().dimensions().stream()
                            .filter(d -> !d.name().isBlank() && terms.startsWith(d.name()))
                            .toList();
            if (possible.size() != 1) {
                return null;
            }
            dim = possible.getFirst();
            body =
                    terms.substring(dim.name().length())
                            .replaceFirst("^(?:分组|分别|的|[，,]|列出|查看|对照){1,2}", "");
        }
        var quotient = QUOTIENT.matcher(body);
        if (quotient.matches()) {
            return quotient(quotient, dim);
        }
        var columns = COLUMNS.matcher(body);
        if (!columns.matches()) {
            return null;
        }
        var a = request.measure(columns.group(1));
        var b = request.measure(columns.group(2));
        if (a == null || b == null || a.equals(b) || !sameTime(a, b)) {
            return null;
        }
        var src = request.source();
        var dates = request.dates();
        var q =
                new SemanticQuery(
                        SemanticQuery.VERSION,
                        src.ds().key(),
                        List.of(
                                SemanticQuery.MetricRef.of(a.key()),
                                SemanticQuery.MetricRef.of(b.key())),
                        List.of(),
                        dim == null ? List.of() : List.of(SemanticQuery.DimensionRef.of(dim.key())),
                        null,
                        null,
                        new TimeSpec(null, null, dates.range(), List.of(), null, null),
                        List.of(),
                        null,
                        null);
        src.queries().compile(q, src.model(), src.scope());
        var notes = new ArrayList<>(List.of("指标：" + a.name(), "指标：" + b.name()));
        if (dim != null) {
            notes.add("分组：" + dim.name());
        }
        notes.add("时间：" + dates.start() + " 至 " + dates.end());
        return new ParseOutcome.Understood(q, QuestionFrame.fromQuery(q, notes), "rule");
    }

    private boolean sameTime(Metric a, Metric b) {
        var model = request.source().model();
        var left = model.caliber(a.defaultCaliber()).orElseThrow();
        var right = model.caliber(b.defaultCaliber()).orElseThrow();
        return Objects.equals(left.timeField(), right.timeField());
    }

    private ParseOutcome.@Nullable Understood recap(java.util.regex.Matcher match) {
        var src = request.source();
        var top = request.measure(match.group(2));
        var bottom = request.measure(match.group(4));
        if (top == null
                || bottom == null
                || !src.plainSum(top)
                || !src.summable(top)
                || !top.equals(request.measure(match.group(3)))
                || !sameTime(top, bottom)) {
            return null;
        }
        var noun = match.group(1);
        if (bottom.equals(src.count())) {
            if (!(noun.equals(bottom.unit()) || bottom.name().equals(noun + "数"))
                    || !new SpokenRowLimits(src.ds(), src.scope(), src.model(), src.metrics())
                            .recordKey(bottom)) {
                return null;
            }
        } else if (!src.summable(bottom)
                || !src.plainSum(bottom)
                || !bottom.equals(request.measure(noun))) {
            return null;
        }
        var plan = src.division(top, bottom, null);
        return plan == null ? null : src.query(plan, request.dates(), List.of(), false, false);
    }

    private ParseOutcome.@Nullable Understood quotient(
            java.util.regex.Matcher match, @Nullable Dimension dim) {
        var src = request.source();
        var above = request.measure(match.group(2));
        var below = request.measure(match.group(3));
        if (above == null
                || below == null
                || !sameTime(above, below)
                || !src.summable(above)
                || !src.plainSum(above)
                || !src.summable(below)
                || !src.plainSum(below)) {
            return null;
        }
        String label = match.group(1);
        String noun = label.replaceFirst("(?:比率|率|比值|均值)$", "");
        if (noun.length() < 2
                || !above.name().startsWith(noun)
                || label.endsWith("率") && !above.unit().equals(below.unit())
                || src.metrics().stream()
                        .anyMatch(m -> m.name().equals(label) || m.synonyms().contains(label))) {
            return null;
        }
        var plan = src.division(above, below, null);
        return plan == null
                ? null
                : src.query(
                        plan,
                        request.dates(),
                        dim == null ? List.of() : List.of(dim.key()),
                        false,
                        false);
    }
}
