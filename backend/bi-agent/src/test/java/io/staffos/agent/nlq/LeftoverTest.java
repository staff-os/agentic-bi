package io.staffos.agent.nlq;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** 没有读懂的词必须报出来，不能因为开头像助词就当作没说过。 */
class LeftoverTest {
    @ParameterizedTest
    @CsvSource({"地推, 地推", "地铁的, 地铁", "的地推, 地推", "新客, 新客", "报告厅, 报告厅", "图书, 图书"})
    void keepsWordsThatStartLikeAParticle(String unread, String word) {
        assertThat(Leftover.words(unread)).extracting(Leftover.Word::text).containsExactly(word);
    }

    @ParameterizedTest
    @CsvSource({"的", "地", "的地"})
    void ignoresParticlesAlone(String unread) {
        assertThat(Leftover.words(unread)).isEmpty();
    }
}
