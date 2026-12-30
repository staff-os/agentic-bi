package io.staffos.query;

import static org.assertj.core.api.Assertions.assertThat;

import io.staffos.common.Scope;
import io.staffos.query.acl.DatasetPolicies;
import io.staffos.query.compile.CompiledQuery;
import io.staffos.query.compile.SemanticCompiler;
import io.staffos.query.demo.DemoModel;
import io.staffos.query.protocol.QueryParser;
import io.staffos.query.protocol.SemanticQuery;
import io.staffos.semantic.model.Dataset;
import io.staffos.semantic.model.Dataset.DatasetField;
import io.staffos.semantic.model.Dimension;
import io.staffos.semantic.model.Enums.Cardinality;
import io.staffos.semantic.model.Enums.DimensionType;
import io.staffos.semantic.model.Enums.JoinType;
import io.staffos.semantic.model.Enums.SemanticType;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/** 验证受控 2 级雪花维表关联（f → r → z）：查询仅引用 2 级维表字段时自动拉入 1 级上级维表并保证拓扑顺序。 */
class SnowflakeJoinTest {
    private static final Scope ROOT = DemoModel.admin("root");

    @Test
    void automaticallyIncludesParentJoinAndOrdersDepth1BeforeDepth2() {
        QueryFixture f =
                new QueryFixture(
                        DatasetPolicies.NONE,
                        model -> {
                            Dataset ds = model.dataset("ds_trade").orElseThrow();
                            List<Dataset.Join> joins = new ArrayList<>();
                            // Intentionally place depth-2 join BEFORE depth-1 join to verify
                            // topological sort
                            joins.add(
                                    new Dataset.Join(
                                            "dim_zone",
                                            "z",
                                            "r.area = z.area",
                                            Cardinality.MANY_TO_ONE,
                                            JoinType.LEFT,
                                            null,
                                            List.of(),
                                            "r"));
                            joins.addAll(ds.joins());

                            List<DatasetField> fields = new ArrayList<>(ds.fields());
                            fields.add(
                                    new DatasetField(
                                            "zone_tier",
                                            "z.zone_tier",
                                            "VARCHAR",
                                            SemanticType.DIMENSION,
                                            0,
                                            "zone_tier",
                                            "战区等级"));

                            Dataset snowflake =
                                    new Dataset(
                                            ds.key(),
                                            ds.name(),
                                            ds.domain(),
                                            ds.type(),
                                            ds.grain(),
                                            ds.dataSource(),
                                            ds.baseTable(),
                                            ds.baseAlias(),
                                            joins,
                                            ds.timeField(),
                                            ds.freshnessSla(),
                                            fields,
                                            ds.baseSql(),
                                            ds.family(),
                                            ds.baseFilters());
                            return model.toBuilder()
                                    .putDataset(snowflake)
                                    .putDimension(
                                            new Dimension(
                                                    "zone_tier",
                                                    "战区等级",
                                                    List.of(),
                                                    "trade",
                                                    DimensionType.NORMAL,
                                                    null,
                                                    List.of()))
                                    .build();
                        });

        SemanticQuery q =
                new QueryParser()
                        .parse(
                                """
                                {
                                  "version": "semq/v1",
                                  "metrics": [{"metric": "gmv"}],
                                  "dimensions": [{"dimension": "zone_tier"}],
                                  "time": {"range": {"relative": "last_week"}}
                                }
                                """);
        CompiledQuery compiled =
                f.compiler.compile(
                        q,
                        f.semantics.current(ROOT),
                        ROOT,
                        new SemanticCompiler.Limits(1000, 10000, false));
        String sql = compiled.sql();
        assertThat(sql)
                .contains("dim_region r")
                .contains("LEFT JOIN dim_zone z ON r.area = z.area");
        assertThat(sql.indexOf("dim_region r")).isLessThan(sql.indexOf("dim_zone z"));
    }
}
