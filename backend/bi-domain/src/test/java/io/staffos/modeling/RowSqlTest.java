package io.staffos.modeling;

import static org.assertj.core.api.Assertions.assertThat;

import io.staffos.query.acl.RowFilter;
import io.staffos.semantic.model.Dataset.DatasetField;
import io.staffos.semantic.model.Enums.SemanticType;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class RowSqlTest {
    private static final DatasetField CHANNEL =
            new DatasetField(
                    "channel", "f.channel", "varchar", SemanticType.DIMENSION, 0, null, "");
    private static final DatasetField AREA =
            new DatasetField("area", "r.area", "varchar", SemanticType.DIMENSION, 0, "area", "");

    @Test
    void rendersAndsOfOrsWithParameters() {
        List<Object> params = new ArrayList<>();
        String sql =
                RowSql.where(
                        List.of(
                                new RowFilter.In(AREA, List.of("华东")),
                                new RowFilter.AnyOf(
                                        List.of(
                                                List.of(
                                                        new RowFilter.In(
                                                                CHANNEL, List.of("直播", "搜索"))),
                                                List.of(
                                                        new RowFilter.In(CHANNEL, List.of("推荐")),
                                                        new RowFilter.In(AREA, List.of("华东")))))),
                        params);
        assertThat(sql)
                .isEqualTo(
                        "r.area IN (?) AND ((f.channel IN (?, ?)) OR (f.channel IN (?) AND r.area"
                                + " IN (?)))");
        assertThat(params).containsExactly("华东", "直播", "搜索", "推荐", "华东");
    }

    @Test
    void excludedValuesAreNegated() {
        List<Object> params = new ArrayList<>();
        var in = new RowFilter.In(CHANNEL, List.of("直播", "搜索"), true);
        assertThat(RowSql.where(List.of(in), params)).isEqualTo("f.channel NOT IN (?, ?)");
        assertThat(params).containsExactly("直播", "搜索");
    }

    @Test
    void emptyValuesAndNoBranchesMeanNoRows() {
        List<Object> params = new ArrayList<>();
        assertThat(
                        RowSql.where(
                                List.of(
                                        new RowFilter.In(AREA, List.of()),
                                        new RowFilter.AnyOf(List.of())),
                                params))
                .isEqualTo("1 = 0 AND 1 = 0");
        assertThat(params).isEmpty();
        assertThat(RowSql.where(List.of(), params)).isEmpty();
    }
}
