package io.staffos.agent;

import static org.assertj.core.api.Assertions.assertThat;

import io.staffos.query.demo.DemoModel;
import io.staffos.query.protocol.SemanticQuery.MetricRef;
import java.util.List;
import org.junit.jupiter.api.Test;

class MetricSequenceTest {
    @Test
    void aliasesReorderOnlyIndependentAndUnambiguousMentions() {
        var base = DemoModel.load(AgentFixture.ANCHOR);
        var a = MetricRef.of("gmv");
        var b = MetricRef.of("refund_amount");
        var original = List.of(a, b);
        var one = base.metric(a.metric()).orElseThrow().withSynonym("入库费").withSynonym("费用");
        var two =
                base.metric(b.metric()).orElseThrow().withSynonym("退回费用").withSynonym("return fee");
        var model = base.toBuilder().putMetric(one).putMetric(two).build();
        assertThat(MetricSequence.order("退回费用及入库费", original, model)).containsExactly(b, a);
        assertThat(MetricSequence.order("RETURN FEE 和入库费", original, model)).containsExactly(b, a);
        assertThat(MetricSequence.order("return feedback以及入库费", original, model))
                .isEqualTo(original);
        assertThat(MetricSequence.order("退回费用及入库费和退回费用", original, model)).isEqualTo(original);
        var collision = model.toBuilder().putMetric(one.withSynonym("退回费用")).build();
        assertThat(MetricSequence.order("退回费用及入库费", original, collision)).isEqualTo(original);
    }
}
