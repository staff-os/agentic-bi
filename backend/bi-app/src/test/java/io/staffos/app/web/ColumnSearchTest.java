package io.staffos.app.web;

import static org.assertj.core.api.Assertions.assertThat;

import io.staffos.datasource.TableMeta;
import java.util.Collections;
import java.util.List;
import org.junit.jupiter.api.Test;

class ColumnSearchTest {
    @Test
    void pagesAfterFilteringAndDistinguishesSchemas() {
        var id = new TableMeta.Column("id", "BIGINT", false, true, "访问编号");
        var title = new TableMeta.Column("title", "TEXT", true, false, null);
        var tables =
                List.of(
                        new TableMeta("a", "visits", "TABLE", null, Collections.nCopies(50, id)),
                        new TableMeta("b", "visits", "VIEW", "日志", List.of(title, id)));
        var first = ColumnSearch.find(tables, "编号", null, 0);
        assertThat(first.total()).isEqualTo(51);
        assertThat(first.hits()).hasSize(50);
        var next = ColumnSearch.find(tables, "visits", "BIGINT", 50);
        assertThat(next.hits()).containsExactly(new ColumnSearch.ColumnHit("b", "visits", id));
        assertThat(next.dataTypes()).containsExactly("BIGINT", "TEXT");
        assertThat(ColumnSearch.find(tables, "b.visits", null, 0).total()).isEqualTo(2);
        assertThat(ColumnSearch.find(tables, "日志", null, 0).total()).isEqualTo(2);
    }
}
