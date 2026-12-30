package io.staffos.app.eval;

import io.staffos.agent.nlq.BoundRequest;
import io.staffos.agent.nlq.Day;
import io.staffos.agent.nlq.ParsedRequest;
import io.staffos.agent.nlq.PlanVerifier;
import io.staffos.agent.nlq.RuleEvidence;
import io.staffos.common.Scope;
import io.staffos.query.protocol.QueryParser;
import io.staffos.query.time.HolidayCalendar;
import io.staffos.query.time.TimeResolver;
import io.staffos.semantic.model.SemanticModel;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collection;
import java.util.stream.Collectors;
import tools.jackson.databind.JsonNode;

/** 只在整轮结束后复核独立首问。报告只含工程题号和原因码，未覆盖不计为一致。 */
final class NluAudit {
    private final StringBuilder rows = new StringBuilder("id\tstatus\tdetail\tschema\n");
    private final QueryParser parser = new QueryParser();
    private final StringBuilder bindings =
            new StringBuilder("id\tsources\tcalibers\tscope\tperiod\tgrain\torder\n");

    void inspect(
            Question q,
            String type,
            JsonNode payload,
            SemanticModel model,
            Scope scope,
            TimeResolver time) {
        rows.append(q.id()).append('\t');
        if (!type.equals("answer")) {
            rows.append("NO_PLAN\t-");
        } else if (!Question.orEmpty(q.after()).isEmpty()
                || q.model() != null
                || "calendar".equals(q.as())) {
            rows.append("OUT_OF_SCOPE\t-");
        } else {
            var request =
                    RuleEvidence.read(
                            q.q(),
                            model,
                            scope,
                            Question.orEmpty(q.limit()),
                            new Day(time.today(), HolidayCalendar.NONE));
            var bound = BoundRequest.bind(request);
            if (bound.isEmpty()) {
                rows.append("UNRESOLVED\t")
                        .append(
                                request.problems().isEmpty()
                                        ? "UNSUPPORTED"
                                        : codes(request.problems()));
            } else {
                var candidate = parser.parse(payload.required("query").toString());
                var differences = PlanVerifier.check(bound.get(), candidate);
                var lineage = payload.path("result").path("lineage");
                var sources = lineage.path("datasets");
                var required = bound.get().reference();
                var expected = java.util.Objects.requireNonNull(required.time());
                var actual = candidate.time();
                var applied =
                        expected.range() != null
                                && actual != null
                                && actual.range() != null
                                && time.resolve(expected, scope.tenant())
                                        .equals(time.resolve(actual, scope.tenant()));
                String coverage =
                        required.dataset() == null
                                ? "FREE"
                                : sources.size() == 1
                                                && required.dataset()
                                                        .equals(sources.path(0).asString(""))
                                        ? "EXACT_SOURCE"
                                        : "CHECK_SOURCE";
                bindings.append(q.id())
                        .append('\t')
                        .append(io.staffos.common.Hashing.sha256(sources.toString()))
                        .append('\t')
                        .append(
                                io.staffos.common.Hashing.sha256(
                                        lineage.path("calibers").toString()))
                        .append('\t')
                        .append(coverage)
                        .append('\t')
                        .append(applied ? "SAME" : "DIFFERENT")
                        .append('\t')
                        .append(
                                actual != null
                                                && java.util.Objects.equals(
                                                        expected.grain(), actual.grain())
                                        ? "SAME"
                                        : "DIFFERENT")
                        .append('\t')
                        .append(
                                required.orderBy().equals(candidate.orderBy())
                                        ? "SAME"
                                        : "DIFFERENT")
                        .append('\n');
                rows.append(
                        differences.isEmpty() ? "MATCH\t-" : "DIFFERENT\t" + codes(differences));
            }
        }
        rows.append('\t').append(ParsedRequest.SCHEMA).append('\n');
    }

    private static String codes(Collection<? extends Enum<?>> reasons) {
        return reasons.stream().map(Enum::name).sorted().collect(Collectors.joining(","));
    }

    void write() throws IOException {
        Files.writeString(Path.of("target", "question-eval", "nlu.tsv"), rows);
        Files.writeString(Path.of("target", "question-eval", "nlu-bindings.tsv"), bindings);
    }
}
