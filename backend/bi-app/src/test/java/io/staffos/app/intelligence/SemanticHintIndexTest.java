package io.staffos.app.intelligence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.anyList;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import io.staffos.app.config.VectorHintSettings;
import io.staffos.app.config.VectorHintSettings.Profile;
import io.staffos.semantic.model.Hint;
import java.util.List;
import java.util.Objects;
import org.junit.jupiter.api.Test;

class SemanticHintIndexTest {
    private final EmbeddingSettings settings = mock(EmbeddingSettings.class);
    private final EmbeddingClient client = mock(EmbeddingClient.class);

    private static Hint hint(String metric) {
        return new Hint(
                "t1",
                "trade",
                metric,
                Hint.Measure.AMOUNT,
                List.of("交易"),
                new Hint.EvidenceRef("受控配置", metric + "@v1", "金额说明"),
                Hint.Topic.TRADE);
    }

    private static Profile profile(String tenant, String key) {
        return new Profile(tenant, key, key + "@v1", List.of(key + "正例"), List.of(key + "反例"));
    }

    private final VectorHintSettings config =
            new VectorHintSettings(
                    true,
                    0.7,
                    0.05,
                    List.of(
                            profile("t1", "a"),
                            profile("t1", "b"),
                            profile("t2", "z"),
                            profile("t1", "hidden")));

    @Test
    void authorizedExamplesOnlyAndCacheInvalidation() {
        when(settings.current("t1")).thenReturn(client);
        when(client.revision()).thenReturn(1L);
        var input = List.of("a正例", "a反例");
        when(client.embed(input)).thenReturn(List.of(new double[] {1, 0}, new double[] {0, 1}));
        when(client.embed(List.of("业务片段"))).thenReturn(List.of(new double[] {1, 0}));
        var index = new SemanticHintIndex(settings, config);
        var first = Objects.requireNonNull(index.recall("t1", "first"));
        var visible = List.of(hint("a"));
        assertThat(first.find("业务片段", visible).metric()).isEqualTo("a");
        first.find("业务片段", visible);
        verify(client, times(1)).embed(input);
        verify(client, times(2)).embed(List.of("业务片段"));
        Objects.requireNonNull(index.recall("t1", "second")).find("业务片段", visible);
        when(client.revision()).thenReturn(2L);
        Objects.requireNonNull(index.recall("t1", "second")).find("业务片段", visible);
        verify(client, times(3)).embed(input);
        assertThat(first.find("业务片段", List.of(hint("missing"))).available()).isFalse();
        verify(client, times(7)).embed(anyList());
    }

    @Test
    void rejectLowScoreNearTieAndCounterexample() {
        when(settings.current("t1")).thenReturn(client);
        var input = List.of("a正例", "a反例", "b正例", "b反例");
        when(client.embed(input))
                .thenReturn(
                        List.of(
                                new double[] {1, 0, 0},
                                new double[] {0, 0, 1},
                                new double[] {0, 1, 0},
                                new double[] {0, 0, -1}));
        var recall =
                Objects.requireNonNull(
                        new SemanticHintIndex(settings, config).recall("t1", "scope"));
        var visible = List.of(hint("a"), hint("b"));
        for (var q :
                List.of(
                        new double[] {.6, .5, .62},
                        new double[] {.71, .7, 0},
                        new double[] {.1, 0, .99})) {
            when(client.embed(List.of("业务片段"))).thenReturn(List.of(q));
            assertThat(recall.find("业务片段", visible).metric()).isBlank();
        }
        when(client.embed(List.of("业务片段"))).thenReturn(List.of(new double[] {1, 0}));
        assertThatThrownBy(() -> recall.find("业务片段", visible))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void absentOrDisabledNeverEmbeds() {
        var disabled = new VectorHintSettings(false, .65, .04, config.profiles());
        assertThat(new SemanticHintIndex(settings, disabled).recall("t1", "scope")).isNull();
        verifyNoInteractions(settings);
        assertThat(new SemanticHintIndex(settings, config).recall("t1", "scope")).isNull();
        verifyNoInteractions(client);
    }
}
