package io.staffos.app.store;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.staffos.metrics.CaliberChange;
import io.staffos.metrics.Definition;
import io.staffos.metrics.MetricChangeStore;
import io.staffos.metrics.MetricService;
import io.staffos.query.demo.DemoModel;
import io.staffos.semantic.model.FieldFilter;
import io.staffos.semantic.model.MetricCaliber;
import io.staffos.semantic.model.NonAdditiveSpec;
import io.staffos.semantic.model.NonAdditiveSpec.WindowChoice;
import io.staffos.semantic.service.InMemorySemanticRepository;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class MetricCaliberReviewsTest {
    /** 沉淀只调整过滤条件，窗口等其余定义必须原样进入评审，生效日期由新版本重新确定。 */
    @Test
    void aSettledFilterKeepsTheRestOfTheDefinition() {
        var model = DemoModel.load(LocalDate.of(2026, 12, 15));
        MetricCaliber c = model.caliber("stock_qty@v1").orElseThrow();
        var window = new NonAdditiveSpec("dt", WindowChoice.MAX, List.of("category"));
        var windowed =
                new MetricCaliber(
                        c.id(),
                        c.metric(),
                        c.version(),
                        c.dataset(),
                        c.aggregation(),
                        c.numerator(),
                        c.denominator(),
                        c.filters(),
                        c.timeField(),
                        c.additivity(),
                        c.scenario(),
                        LocalDate.of(2026, 1, 1),
                        c.effectiveTo(),
                        c.status(),
                        c.approver(),
                        c.expression(),
                        c.replaces(),
                        window,
                        null);
        var semantics =
                new InMemorySemanticRepository(model.toBuilder().putCaliber(windowed).build());
        MetricService metrics = mock();
        CaliberChange draft = mock();
        when(draft.caliberId()).thenReturn("stock_qty@v2");
        when(metrics.create(any(), any(), any(), any())).thenReturn(draft);
        when(metrics.submit(any(), any(), org.mockito.ArgumentMatchers.anyInt(), any()))
                .thenReturn(draft);
        var filters = List.of(new FieldFilter("category", "ne", List.of("食品")));
        var steward = DemoModel.steward("sam");

        new MetricCaliberReviews(semantics, metrics, mock(), mock(MetricChangeStore.class))
                .submit(steward, "stock_qty", filters, "排除食品");

        var sent = ArgumentCaptor.forClass(Definition.class);
        verify(metrics).create(eq(steward), eq("stock_qty"), sent.capture(), eq("排除食品"));
        assertThat(sent.getValue().nonAdditive()).isEqualTo(window);
        assertThat(sent.getValue().filters()).isEqualTo(filters);
        assertThat(sent.getValue().aggregation()).isEqualTo(c.aggregation());
        assertThat(sent.getValue().additivity()).isEqualTo(c.additivity());
        assertThat(sent.getValue().effectiveFrom()).isNull();
    }
}
