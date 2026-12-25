package io.staffos.common.mask;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class MaskPatternTest {

    @Test
    void fullMasksEverything() {
        assertThat(MaskPattern.FULL.apply("13812345678")).isEqualTo("******");
        assertThat(MaskPattern.FULL.apply(42)).isEqualTo("******");
    }

    @Test
    void keepEndsKeepsThreeAndFour() {
        assertThat(MaskPattern.KEEP_ENDS.apply("13812345678")).isEqualTo("138****5678");
        assertThat(MaskPattern.KEEP_ENDS.apply("12345678")).isEqualTo("123*5678");
        assertThat(MaskPattern.KEEP_ENDS.apply("1234567")).isEqualTo("******");
    }

    @Test
    void firstCharKeepsTheFirstCodePoint() {
        assertThat(MaskPattern.FIRST_CHAR.apply("张三丰")).isEqualTo("张**");
        assertThat(MaskPattern.FIRST_CHAR.apply("😀ab")).isEqualTo("😀**");
        assertThat(MaskPattern.FIRST_CHAR.apply("")).isEmpty();
    }

    @Test
    void differentPatternsCombineToFull() {
        for (MaskPattern a : MaskPattern.values()) {
            for (MaskPattern b : MaskPattern.values()) {
                assertThat(a.strictest(b)).isEqualTo(a == b ? a : MaskPattern.FULL);
            }
        }
    }

    @Test
    void nullStaysNull() {
        for (MaskPattern p : MaskPattern.values()) {
            assertThat(p.apply(null)).isNull();
        }
    }

    @Test
    void codesRoundTrip() {
        for (MaskPattern p : MaskPattern.values()) {
            assertThat(MaskPattern.of(p.code())).isEqualTo(p);
            assertThat(p.label()).isNotBlank();
        }
        assertThat(MaskPattern.of("nope")).isNull();
        assertThat(MaskPattern.of(null)).isNull();
    }
}
