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
import io.staffos.semantic.model.FieldFilter;
import io.staffos.semantic.model.SemanticModel;
import io.staffos.semantic.model.TableFamily;
import io.staffos.semantic.model.TimePartitionBinding;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/** 验证数据集主表与维表的来源表级默认过滤下推至 JOIN 前单表子查询，并进入字段血缘。 */
class BaseFilterCompilerTest {
    private static final Scope ROOT = DemoModel.admin("root");
    private static final LocalDate CUTOVER = LocalDate.of(2026, 12, 10);

    @Test
    void pushesBaseAndJoinFiltersIntoSingleTableSubqueriesBeforeJoin() {
        QueryFixture f =
                new QueryFixture(
                        DatasetPolicies.NONE,
                        model -> {
                            Dataset ds = model.dataset("ds_trade").orElseThrow();
                            List<Dataset.Join> nextJoins = new ArrayList<>();
                            for (Dataset.Join j : ds.joins()) {
                                if ("r".equals(j.alias())) {
                                    nextJoins.add(
                                            new Dataset.Join(
                                                    j.table(),
                                                    j.alias(),
                                                    j.on(),
                                                    j.cardinality(),
                                                    j.type(),
                                                    j.binding(),
                                                    List.of(
                                                            new FieldFilter(
                                                                    "area", "eq", List.of("华东")))));
                                } else {
                                    nextJoins.add(j);
                                }
                            }
                            Dataset filtered =
                                    new Dataset(
                                            ds.key(),
                                            ds.name(),
                                            ds.domain(),
                                            ds.type(),
                                            ds.grain(),
                                            ds.dataSource(),
                                            ds.baseTable(),
                                            ds.baseAlias(),
                                            nextJoins,
                                            ds.timeField(),
                                            ds.freshnessSla(),
                                            ds.fields(),
                                            ds.baseSql(),
                                            ds.family(),
                                            List.of(
                                                    new FieldFilter(
                                                            "channel", "ne", List.of("线下"))));
                            return model.toBuilder().putDataset(filtered).build();
                        });

        SemanticQuery q =
                new QueryParser()
                        .parse(
                                """
                                {
                                  "version": "semq/v1",
                                  "metrics": [{"metric": "gmv"}],
                                  "dimensions": [{"dimension": "area"}],
                                  "time": {"range": {"relative": "last_week"}}
                                }
                                """);
        CompiledQuery compiled =
                f.compiler.compile(
                        q,
                        f.semantics.current(ROOT),
                        ROOT,
                        new SemanticCompiler.Limits(1000, 10000, false));
        assertThat(compiled.sql())
                .contains("(SELECT * FROM fct_trade_di WHERE channel <> ?) f")
                .contains("JOIN (SELECT * FROM dim_region WHERE area = ?) r");
        assertThat(compiled.params()).contains("线下", "华东");
        assertThat(compiled.fieldTraces())
                .anySatisfy(tr -> {
                    assertThat(tr.role()).isEqualTo("DATASET_FILTER");
                    assertThat(tr.fieldKey()).isEqualTo("channel");
                })
                .anySatisfy(tr -> {
                    assertThat(tr.role()).isEqualTo("DATASET_FILTER");
                    assertThat(tr.fieldKey()).isEqualTo("area");
                });
        var model = f.semantics.current(ROOT);
        var probed =
                f.compiler
                        .values(
                                model,
                                model.dataset("ds_trade").orElseThrow(),
                                "area",
                                ROOT,
                                List.of(),
                                20)
                        .orElseThrow();
        assertThat(probed.sql()).contains("FROM (SELECT * FROM dim_region WHERE area = ?) r");
        assertThat(probed.params()).contains("华东");
    }

    @Test
    void pushesBaseFiltersIntoEachSegmentedTableBranch() {
        SemanticModel baseModel = DemoModel.load(QueryFixture.ANCHOR);
        Dataset ds = baseModel.dataset("ds_trade").orElseThrow();
        TableFamily family =
                new TableFamily(
                        List.of(
                                new TimePartitionBinding(
                                        ds.baseTable(), null, CUTOVER.minusDays(1), "历史"),
                                new TimePartitionBinding(
                                        ds.baseTable() + "_new", CUTOVER, null, "当前")),
                        List.of("dt", "pay_amount", "channel", "is_test_account", "region_code"));
        Dataset segmented =
                new Dataset(
                        ds.key(),
                        ds.name(),
                        ds.domain(),
                        ds.type(),
                        ds.grain(),
                        ds.dataSource(),
                        ds.baseTable(),
                        ds.baseAlias(),
                        ds.joins(),
                        ds.timeField(),
                        ds.freshnessSla(),
                        ds.fields(),
                        ds.baseSql(),
                        family,
                        List.of(new FieldFilter("channel", "ne", List.of("线下"))));

        QueryFixture f =
                new QueryFixture(
                        DatasetPolicies.NONE, m -> m.toBuilder().putDataset(segmented).build());
        SemanticQuery q =
                new QueryParser()
                        .parse(
                                """
                                {
                                  "version": "semq/v1",
                                  "metrics": [{"metric": "gmv"}],
                                  "time": {"range": {"relative": "last_week"}}
                                }
                                """);
        CompiledQuery compiled =
                f.compiler.compile(
                        q,
                        f.semantics.current(ROOT),
                        ROOT,
                        new SemanticCompiler.Limits(1000, 10000, false));
        assertThat(compiled.sql()).contains("UNION ALL").contains("AND (channel <> ?)");
        long count = compiled.params().stream().filter("线下"::equals).count();
        assertThat(count).isEqualTo(2);
    }
}
