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

    /** 一个字也能限定范围，否定词同样不能丢。 */
    @ParameterizedTest
    @CsvSource({"猫的, 猫", "的猫, 猫", "男, 男", "不是, 不", "5所, 5所", "为高的, 高", "是低的, 低", "花的, 花"})
    void keepsSingleCharacterConditions(String unread, String word) {
        assertThat(Leftover.words(unread)).extracting(Leftover.Word::text).containsExactly(word);
    }

    /** 动作、比较和数量用字不改变统计范围。 */
    @ParameterizedTest
    @CsvSource({
        "花了", "收了", "各月", "比", "高", "中的", "三个", "是不是", "或者", "它的", "已", "花", "够吗", "出个", "这块"
    })
    void ignoresSingleFunctionCharacters(String unread) {
        assertThat(Leftover.words(unread)).isEmpty();
    }

    @ParameterizedTest
    @CsvSource({"的", "地", "的地"})
    void ignoresParticlesAlone(String unread) {
        assertThat(Leftover.words(unread)).isEmpty();
    }
}
