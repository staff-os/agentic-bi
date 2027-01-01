package io.staffos.agent.nlq;

import static org.assertj.core.api.Assertions.assertThat;

import io.staffos.query.protocol.FilterNode;
import io.staffos.query.protocol.SemanticQuery;
import io.staffos.query.protocol.TimeSpec;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** 修改入口原样还原每个组成部分。样例的每一项都不是默认值，漏抄任何一项都会不相等。 */
class EditorTest {
    private static final TimeSpec TIME =
            new TimeSpec(
                    "dt",
                    "week",
                    TimeSpec.TimeRange.relative("last_week", 1),
                    List.of("wow"),
                    "UTC",
                    "fiscal",
                    TimeSpec.WORKDAY);

    private static final SemanticQuery QUERY =
            new SemanticQuery(
                    "semq/v0",
                    "ds_trade",
                    List.of(SemanticQuery.MetricRef.of("gmv")),
                    List.of(new SemanticQuery.Derived("doubled", "gmv * 2")),
                    List.of(SemanticQuery.DimensionRef.of("channel")),
                    FilterNode.leaf("area", "eq", "华东"),
                    FilterNode.leaf("gmv", "gt", 1),
                    TIME,
                    List.of(new SemanticQuery.OrderBy("gmv", true)),
                    3,
                    new SemanticQuery.Options("detail", 0.0, "bypass", 1000));

    private static final QuestionFrame FRAME =
            new QuestionFrame(
                    List.of("gmv"),
                    List.of("channel"),
                    Map.of("area", List.of("华东")),
                    Map.of("channel", List.of("直播")),
                    List.of(new Threshold("gmv", "gt", BigDecimal.ONE)),
                    new Dates(LocalDate.EPOCH, LocalDate.EPOCH),
                    "last_n_weeks",
                    8,
                    "week",
                    "wow",
                    QuestionFrame.SHARE,
                    3,
                    true,
                    Threshold.CHANGE,
                    List.of("指标：GMV"),
                    Extra.NONE.withDays(TimeSpec.WORKDAY));

    @Test
    void nothingIsLostWhenNothingIsChanged() throws Exception {
        assertThat(QUERY.edit().build()).isEqualTo(QUERY);
        assertThat(TIME.edit().build()).isEqualTo(TIME);
        assertThat(FRAME.edit().build()).isEqualTo(FRAME);
        for (Record sample : List.of(QUERY, TIME, FRAME)) {
            for (var part : sample.getClass().getRecordComponents()) {
                assertThat(part.getAccessor().invoke(sample))
                        .as("样例须给 " + part.getName() + " 一个非默认值")
                        .isNotIn(null, false, List.of(), Map.of(), Extra.NONE);
            }
        }
    }

    @Test
    void onlyTheNamedPartChanges() {
        assertThat(QUERY.edit().limit(null).build())
                .usingRecursiveComparison()
                .ignoringFields("limit")
                .isEqualTo(QUERY);
        assertThat(QUERY.edit().limit(null).build().limit()).isNull();
        assertThat(TIME.edit().range(null).build().days()).isEqualTo(TimeSpec.WORKDAY);
        // 构造时的约束仍然生效：去掉对比后，按变化的排名也不成立。
        assertThat(FRAME.edit().compare(null).build().top()).isNull();
    }
}
