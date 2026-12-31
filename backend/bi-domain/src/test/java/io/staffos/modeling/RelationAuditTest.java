package io.staffos.modeling;

import static org.assertj.core.api.Assertions.assertThat;

import io.staffos.datasource.jdbc.JoinAudit;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class RelationAuditTest {
    @Test
    void equalTotalsDoNotCancelOutStructuralErrors() {
        var same = List.of(new JoinAudit.Sum(BigDecimal.ZERO, BigDecimal.ZERO));
        var duplicate = new JoinAudit(3, 5, 3L, 3L, 0, 2, 0, 1, same);
        var identity = new JoinAudit(3, 3, 2L, 2L, 0, 0, 0, 0, same);
        var changed =
                new JoinAudit(
                        3,
                        3,
                        3L,
                        3L,
                        0,
                        0,
                        0,
                        0,
                        List.of(new JoinAudit.Sum(BigDecimal.ZERO, BigDecimal.ONE)));
        var missing =
                new JoinAudit(3, 3, 3L, 3L, 0, 0, 0, 0, List.of(new JoinAudit.Sum(null, null)));
        for (var value : List.of(duplicate, identity, changed, missing)) {
            var result = RelationAudit.summarize("l", value, List.of("metric"));
            assertThat(result.status()).isEqualTo(value == missing ? "UNKNOWN" : "FAILED");
            List<Issue> issues = new ArrayList<>();
            var join = new DatasetSpec.JoinSpec("target", "l", null, null, List.of(), "proof");
            PublishChecks.joinIssues(join, result.check(), issues);
            assertThat(issues).singleElement().matches(Issue::blocking);
        }
    }
}
