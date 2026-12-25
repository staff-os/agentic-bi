package io.staffos.analysis;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.staffos.common.BiException;
import java.util.Collections;
import java.util.List;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

class SeriesAnalyticsTest {
    @Test
    void linearTrendAndPermutation() {
        var r =
                SeriesAnalytics.analyze(
                        IntStream.range(0, 20).mapToObj(i -> (double) i).toList(), 3, 4);
        assertThat(r.method()).isEqualTo("linear");
        assertThat(r.forecast())
                .extracting(SeriesAnalytics.Estimate::value)
                .containsExactly(20d, 21d, 22d);
        assertThat(r.mae()).isZero();
        assertThat(r.test().trials()).isEqualTo(4096);
        assertThat(r.test().pValue()).isEqualTo(1.0 / 4096);
    }

    @Test
    void fixedSamplingMatchesOriginalEngine() {
        var values = IntStream.range(0, 56).mapToObj(i -> ((i * 13 + 7) % 23) * 1.5).toList();
        var result = SeriesAnalytics.analyze(values, 5, 7);
        assertThat(result.test().pValue()).isEqualTo(0.9697265625);
        assertThat(result).isEqualTo(SeriesAnalytics.analyze(values, 5, 7));
    }

    @Test
    void repeatedCalendarPeaksAndIsolatedDrop() {
        var values = new java.util.ArrayList<Double>();
        for (int i = 0; i < 6; i++) {
            values.addAll(List.of(100d, 100d, 100d, 190d));
        }
        var r = SeriesAnalytics.analyze(values, 5, 4);
        assertThat(r.method()).isEqualTo("seasonal");
        assertThat(r.forecast())
                .extracting(SeriesAnalytics.Estimate::value)
                .containsExactly(100d, 100d, 100d, 190d, 100d);
        assertThat(r.anomalies()).isEmpty();
        values.set(23, 20d);
        assertThat(SeriesAnalytics.analyze(values, 3, 4).anomalies())
                .extracting(SeriesAnalytics.Anomaly::index)
                .containsExactly(23);
    }

    @Test
    void exactTestAndStableSeries() {
        var r = SeriesAnalytics.analyze(Collections.nCopies(8, 10d), 3, 7);
        assertThat(r.method()).isEqualTo("last");
        assertThat(r.anomalies()).isEmpty();
        assertThat(r.test().exact()).isTrue();
        assertThat(r.test().trials()).isEqualTo(70);
        assertThat(r.test().pValue()).isEqualTo(1);
        var step = SeriesAnalytics.analyze(List.of(0d, 0d, 0d, 0d, 1d, 1d, 1d, 1d), 1, 7);
        assertThat(step.test().pValue()).isEqualTo(2.0 / 70);
        assertThat(SeriesAnalytics.analyze(Collections.nCopies(9, 1d), 1, 7).test().trials())
                .isEqualTo(126);
    }

    @Test
    void latestPointAgreesWithTheAnomalyList() {
        for (int season : List.of(4, 7, 12)) {
            for (int n = 8; n <= 60; n++) {
                for (double last : List.of(-40d, 0d, 9d, 60d)) {
                    var values = new java.util.ArrayList<Double>();
                    for (int i = 0; i < n; i++) {
                        values.add(
                                100 + i % season * 3 + (i * 13 + 7) % 5 + (i == n - 1 ? last : 0));
                    }
                    var latest = SeriesAnalytics.latest(values, season);
                    int end = n - 1;
                    var listed =
                            SeriesAnalytics.analyze(values, 1, season).anomalies().stream()
                                    .filter(a -> a.index() == end)
                                    .findFirst();
                    assertThat(latest.anomalous()).isEqualTo(listed.isPresent());
                    listed.ifPresent(a -> {
                        assertThat(latest.score()).isEqualTo(a.score());
                        assertThat(latest.baseline()).isEqualTo(a.baseline());
                        assertThat(
                                        latest.actual() < latest.low()
                                                || latest.actual() > latest.high())
                                .isTrue();
                    });
                }
            }
        }
        assertThatThrownBy(() -> SeriesAnalytics.latest(Collections.nCopies(7, 1d), 7))
                .isInstanceOf(BiException.class);
    }

    @Test
    void inputLimits() {
        for (int n : List.of(7, 181)) {
            assertThatThrownBy(() -> SeriesAnalytics.analyze(Collections.nCopies(n, 1.0), 1, 7))
                    .isInstanceOf(BiException.class);
        }
        for (double bad : List.of(Double.NaN, Double.POSITIVE_INFINITY, 1e31)) {
            assertThatThrownBy(() -> SeriesAnalytics.analyze(Collections.nCopies(10, bad), 1, 7))
                    .isInstanceOf(BiException.class);
        }
        assertThatThrownBy(() -> SeriesAnalytics.analyze(Collections.nCopies(10, 1d), 13, 7))
                .isInstanceOf(BiException.class);
        assertThatThrownBy(() -> SeriesAnalytics.analyze(Collections.nCopies(10, 1d), 1, 1))
                .isInstanceOf(BiException.class);
        assertThat(SeriesAnalytics.analyze(Collections.nCopies(180, 1d), 12, 52).forecast())
                .hasSize(12);
    }
}
