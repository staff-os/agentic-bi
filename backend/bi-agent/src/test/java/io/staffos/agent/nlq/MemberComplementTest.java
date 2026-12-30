package io.staffos.agent.nlq;

import static org.assertj.core.api.Assertions.assertThat;

import io.staffos.query.demo.DemoModel;
import io.staffos.semantic.model.Dimension;
import io.staffos.semantic.model.Dimension.DimensionValue;
import java.util.List;
import org.junit.jupiter.api.Test;

class MemberComplementTest {
    @Test
    void noInferredOppositesAndNoImplicitPrecedence() {
        var model = DemoModel.load(java.time.LocalDate.of(2025, 6, 15));
        var user = DemoModel.steward("sam");
        var metrics = List.of("gmv");
        var d = model.dimension("channel").orElseThrow();
        var target = new DimensionValue("留样", List.of(), null, List.of("外送"));
        var item = new DimensionValue("送检", List.of(), null, List.of("外送"));
        var declared = model.toBuilder().putDimension(with(d, List.of(target))).build();
        assertThat(MemberComplement.resolve("外送", model, user, metrics)).isNull();
        assertThat(MemberComplement.resolve("外送", declared, user, metrics))
                .isEqualTo(new MemberComplement(d.key(), "留样"));
        assertThat(MemberComplement.resolve("外送", declared, user, List.of("unknown"))).isNull();
        var duplicate = model.toBuilder().putDimension(with(d, List.of(target, item))).build();
        assertThat(MemberComplement.resolve("外送", duplicate, user, metrics)).isNull();
        var literal = new DimensionValue("外送", List.of(), null);
        var real = model.toBuilder().putDimension(with(d, List.of(target, literal))).build();
        assertThat(MemberComplement.resolve("外送", real, user, metrics)).isNull();
    }

    private static Dimension with(Dimension d, List<DimensionValue> values) {
        return new Dimension(
                d.key(), d.name(), d.synonyms(), d.domain(), d.type(), d.parent(), values);
    }
}
