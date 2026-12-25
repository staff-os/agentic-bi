package io.staffos.query.protocol;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;

class SemanticQueryDifferenceTest {

    private static SemanticQuery query(
            String dataset, String metric, List<String> dims, FilterNode filter) {
        return new SemanticQuery(
                "semq/v1",
                dataset,
                List.of(SemanticQuery.MetricRef.of(metric)),
                List.of(),
                dims.stream().map(SemanticQuery.DimensionRef::of).toList(),
                filter,
                null,
                new TimeSpec(
                        null,
                        null,
                        TimeSpec.TimeRange.relative("last_week", null),
                        List.of(),
                        null,
                        null),
                List.of(),
                100,
                null);
    }

    @Test
    void detectsMetricReplacementFilterAdditionAndStripsLiteralValues() {
        SemanticQuery original = query("ds_trade", "gmv", List.of("channel"), null);
        FilterNode sensitiveFilter = FilterNode.leaf("is_test", "eq", "SECRET_VALUE_99");
        SemanticQuery edited =
                query("ds_trade", "refund_amount", List.of("channel", "area"), sensitiveFilter);

        var diff = SemanticQueryDifference.compare(original, edited);

        assertThat(diff.empty()).isFalse();
        assertThat(diff.signature()).hasSize(16);
        assertThat(diff.changes())
                .extracting(SemanticQueryDifference.ChangeEntry::kind)
                .containsExactlyInAnyOrder(
                        SemanticQueryDifference.ChangeKind.METRIC_REPLACED,
                        SemanticQueryDifference.ChangeKind.DIMENSION_CHANGED,
                        SemanticQueryDifference.ChangeKind.FILTER_ADDED);

        // Literal filter values must never appear in the diff summary.
        String serialized = diff.changes().toString();
        assertThat(serialized).doesNotContain("SECRET_VALUE_99");
        assertThat(serialized).contains("is_test:eq");
    }

    @Test
    void identicalQueriesProduceEmptyDifference() {
        SemanticQuery q = query("ds_trade", "gmv", List.of("channel"), null);
        var diff = SemanticQueryDifference.compare(q, q);
        assertThat(diff.empty()).isTrue();
        assertThat(diff.signature()).isEmpty();
    }
}
