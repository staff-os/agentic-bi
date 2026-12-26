package io.staffos.agent;

import static org.assertj.core.api.Assertions.assertThat;

import io.staffos.agent.nlq.Extra;
import io.staffos.agent.nlq.ParseOutcome;
import io.staffos.agent.nlq.QuestionFrame;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class ExcludedGrainTest {
    private static ParseOutcome grouped(String by) {
        var frame =
                new QuestionFrame(
                        List.of("gmv"),
                        List.of(by),
                        Map.of(),
                        Map.of("area", List.of("华东")),
                        List.of(),
                        null,
                        "last_month",
                        null,
                        null,
                        null,
                        null,
                        null,
                        false,
                        null,
                        List.of(),
                        Extra.NONE);
        return new ParseOutcome.Understood(frame.toQuery(), frame, "rule");
    }

    @Test
    void onlyInterceptAmbiguousGroupingOfTheExcludedDimension() {
        var area = grouped("area");
        assertThat(DatasetPicker.confirmGrain("排除华东后其余各大区销售额总计", area))
                .isInstanceOf(ParseOutcome.Clarify.class);
        assertThat(DatasetPicker.confirmGrain("排除华东后其余各大区销售额分别合计", area)).isSameAs(area);
        var channel = grouped("channel");
        assertThat(DatasetPicker.confirmGrain("排除华东后各渠道销售额合计", channel)).isSameAs(channel);
    }
}
