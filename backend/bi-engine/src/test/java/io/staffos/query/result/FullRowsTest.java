package io.staffos.query.result;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Collections;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** 预览不能当作全部行使用。 */
class FullRowsTest {
    private static QueryResult result(int shown, int total, boolean truncated) {
        return new QueryResult(
                "ok",
                List.of(),
                Collections.nCopies(shown, Map.of("gmv", 1)),
                null,
                total,
                truncated,
                "",
                null,
                List.of(),
                false,
                "",
                List.of(),
                null,
                null);
    }

    @Test
    void aPreviewWithMoreRowsBehindItIsRefused() {
        assertThatThrownBy(() -> new FullRows(result(20, 64, false)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("共 64 行，读到 20 行");
    }

    @Test
    void reachingTheLimitIsReportedRatherThanHidden() {
        assertThat(new FullRows(result(3, 3, false)).truncated()).isFalse();
        assertThat(new FullRows(result(3, 3, true)).truncated()).isTrue();
    }
}
