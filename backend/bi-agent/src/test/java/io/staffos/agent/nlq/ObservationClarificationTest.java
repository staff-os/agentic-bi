package io.staffos.agent.nlq;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class ObservationClarificationTest {
    @Test
    void requestsTheMissingEvidence() {
        assertThat(SpokenScope.missingMeasure("上周没填的有几条")).contains("原始字段", "记录对象");
        assertThat(SpokenScope.missingMeasure("昨天来了几位不同的居民")).contains("身份标识", "去重");
        assertThat(SpokenScope.missingMeasure("本月减免了多少单")).contains("业务口径", "金额为零");
        assertThat(SpokenScope.missingMeasure("收款之后又退回的次数")).contains("时间字段", "关联标识");
    }
}
