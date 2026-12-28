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
                var differences =
                        PlanVerifier.check(
                                bound.get(), parser.parse(payload.required("query").toString()));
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
    }
}
