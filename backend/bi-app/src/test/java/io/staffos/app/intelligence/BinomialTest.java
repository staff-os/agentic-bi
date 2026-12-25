package io.staffos.app.intelligence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import org.junit.jupiter.api.Test;

class BinomialTest {
    @Test
    void theThresholdsMatchThePublishedRequirements() {
        assertThat(Binomial.needed(0, 0.95)).isEqualTo(59);
        assertThat(Binomial.needed(1, 0.95)).isEqualTo(93);
        assertThat(Binomial.needed(2, 0.95)).isEqualTo(124);
        assertThat(Binomial.reaches(0, 58, 0.95)).isFalse();
        assertThat(Binomial.reaches(0, 59, 0.95)).isTrue();
        assertThat(Binomial.reaches(1, 92, 0.95)).isFalse();
    }

    @Test
    void theLowerBoundIsExact() {
        // 全部正确时下界是 0.05 的 1/n 次方。
        assertThat(Binomial.lower(59, 59)).isCloseTo(Math.pow(0.05, 1.0 / 59), within(1e-9));
        // 与 scripts/p4 的 interval(8, 10, 0.05) 相同。
        assertThat(Binomial.lower(8, 10)).isCloseTo(0.49310, within(1e-4));
        assertThat(Binomial.lower(0, 5)).isZero();
        assertThat(Binomial.lower(4_990, 5_000)).isBetween(0.99, 0.998);
    }
}
