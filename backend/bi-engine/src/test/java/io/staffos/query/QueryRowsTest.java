package io.staffos.query;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.staffos.common.BiException;
import io.staffos.query.demo.DemoModel;
import org.junit.jupiter.api.Test;

class QueryRowsTest {
    private static final String DAILY =
            "{'metrics':['gmv'],'time':{'range':{'relative':'last_n_days','n':30},'grain':'day'}}";

    @Test
    void onlyTheFullPageCanFeedCalculations() {
        var service = new QueryFixture().service;
        var scope = DemoModel.admin("query-rows");
        var q = Q.of(DAILY);
        var preview = service.execute(q, scope);
        assertThat(preview.rows()).hasSize(20);
        assertThat(preview.rowCount()).isEqualTo(30);
        // 即便引擎内部误传入未标截断的问数预览，也不能用于计算。
        var mistaken = new QueryRows(preview, null);
        assertThat(mistaken.complete()).isFalse();
        assertThatThrownBy(mistaken::rows).isInstanceOf(BiException.class);
        assertThatThrownBy(mistaken::pageRows).isInstanceOf(BiException.class);
        var full = service.page(q.withLimit(30), scope);
        assertThat(full.complete()).isTrue();
        assertThat(full.rows()).hasSize(30);
        var partial = service.page(q.withLimit(29), scope);
        assertThat(partial.complete()).isFalse();
        assertThat(partial.pageRows()).hasSize(29);
        assertThatThrownBy(partial::rows).isInstanceOf(BiException.class);
        var cached = service.page(q.withLimit(29), scope);
        assertThat(cached.result().cached()).isTrue();
        assertThat(cached.complete()).isFalse();
        assertThatThrownBy(cached::rows).isInstanceOf(BiException.class);
    }

    @Test
    void explicitLimitCountsOnlyForReplayOfThatRequest() {
        var fixture = QueryFixture.shared();
        var scope = DemoModel.admin("query-rows");
        var q = Q.of(DAILY).withLimit(5);
        var replay = fixture.service.allRows(q, fixture.semantics.current(scope), scope);
        assertThat(replay.complete()).isTrue();
        assertThat(replay.rows()).hasSize(5);
        assertThat(fixture.service.analysisData(q, scope).data().complete()).isFalse();
    }
}
