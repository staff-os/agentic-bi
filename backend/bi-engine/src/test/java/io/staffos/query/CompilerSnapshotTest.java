package io.staffos.query;

import static org.assertj.core.api.Assertions.assertThat;

import io.staffos.query.compile.CompiledQuery;
import io.staffos.query.compile.SemanticCompiler;
import io.staffos.query.demo.DemoModel;
import io.staffos.semantic.model.DataSource;
import io.staffos.semantic.model.SemanticModel;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * Golden SQL snapshots per dialect. A change in generated SQL fails the build until the snapshot is
 * reviewed and updated with {@code -Dgolden.update=true}; the diff then shows up in review.
 */
class CompilerSnapshotTest {
    private static final Path GOLDEN = Path.of("src/test/resources/golden");
    private static final QueryFixture F = QueryFixture.shared();

    static Stream<Arguments> cases() {
        List<String[]> queries =
                List.of(
                        new String[] {
                            "gmv_by_channel_last_week",
                            "{'metrics':['gmv'],'dimensions':['channel'],'time':{'range':{'relative':'last_week'}},"
                                + "'order_by':[{'field':'gmv','desc':true}]}"
                        },
                        new String[] {
                            "weekly_trend_east",
                            "{'metrics':['gmv','order_cnt'],'dimensions':['channel'],"
                                + "'filters':{'field':'area','op':'eq','value':'华东区'},"
                                + "'time':{'grain':'week','range':{'relative':'last_n_weeks','n':4}}}"
                        },
                        new String[] {
                            "ratio_with_compare_and_total",
                            "{'metrics':['gmv','pay_cvr'],'dimensions':['area'],"
                                + "'time':{'range':{'relative':'last_week'},'compare':['wow','yoy']},"
                                + "'options':{'rollup':'total'}}"
                        },
                        new String[] {
                            "rolling_days_with_previous_period",
                            "{'metrics':['gmv','pay_cvr'],'dimensions':['area'],"
                                + "'time':{'range':{'relative':'last_n_days','n':30},'compare':['pop']},"
                                + "'having':{'field':'gmv_pop','op':'lt','value':-0.05}}"
                        },
                        new String[] {
                            "drill_across_semi_additive",
                            "{'metrics':['gmv','stock_qty'],'dimensions':['area'],"
                                + "'time':{'grain':'month','range':{'relative':'last_n_months','n':2}}}"
                        },
                        new String[] {
                            "derived_having_order",
                            "{'metrics':['gmv','order_cnt'],'derived':[{'name':'aov','expr':'gmv /"
                                + " order_cnt'}],"
                                + "'dimensions':['province'],'having':{'field':'gmv','op':'gt','value':100000},"
                                + "'time':{'range':{'relative':'this_month'}},'order_by':[{'field':'aov','desc':true}],"
                                + "'limit':5}"
                        },
                        new String[] {
                            "share_and_rank_by_quarter",
                            "{'metrics':['gmv'],'derived':[{'name':'gmv_share','expr':'share(gmv)'},"
                                + "{'name':'gmv_rank_top','expr':'rank_top(gmv)'}],'dimensions':['province'],"
                                + "'having':{'field':'gmv_rank_top','op':'lt','value':0.1},"
                                + "'time':{'grain':'quarter','range':{'relative':'ytd'}},"
                                + "'order_by':[{'field':'gmv_share','desc':true}]}"
                        },
                        new String[] {
                            "ratio_of_two_metrics",
                            "{'metrics':['refund_amount','gmv'],'derived':[{'name':'metric_ratio','expr':'ratio(refund_amount,"
                                + " gmv)'}],"
                                + "'dimensions':['province'],'having':{'field':'metric_ratio','op':'gt','value':0.05},"
                                + "'time':{'range':{'relative':'last_week'}},"
                                + "'order_by':[{'field':'metric_ratio','desc':true}],'limit':5}"
                        },
                        new String[] {
                            "change_of_a_share",
                            "{'metrics':['gmv'],'derived':[{'name':'gmv_share','expr':'share(gmv)'}],"
                                + "'dimensions':['channel'],"
                                + "'having':{'field':'gmv_share_pop_diff','op':'lt','value':-0.01},"
                                + "'time':{'range':{'relative':'last_n_days','n':30},'compare':['pop']},"
                                + "'order_by':[{'field':'gmv_share_pop_diff','desc':false}],'limit':3}"
                        },
                        new String[] {
                            "change_of_a_ratio",
                            "{'metrics':['refund_amount','gmv'],'derived':[{'name':'metric_ratio','expr':'ratio(refund_amount,"
                                + " gmv)'}],'dimensions':['province'],"
                                + "'having':{'field':'metric_ratio_wow_diff','op':'gt','value':0},"
                                + "'time':{'range':{'relative':'last_week'},'compare':['wow']},"
                                + "'options':{'rollup':'total'}}"
                        },
                        new String[] {
                            "ranked_by_amount_of_change",
                            "{'metrics':['gmv','pay_cvr'],"
                                + "'derived':[{'name':'gmv_delta','expr':'delta(gmv)'}],"
                                + "'dimensions':['province'],'having':{'and':[{'field':'gmv_wow','op':'lt','value':0},"
                                + "{'field':'pay_cvr_wow_diff','op':'gt','value':0}]},"
                                + "'time':{'range':{'relative':'last_week'},'compare':['wow']},"
                                + "'order_by':[{'field':'gmv_delta','desc':false}],'limit':5}"
                        },
                        new String[] {
                            "ranked_by_rate_of_change",
                            "{'metrics':['gmv'],'dimensions':['province'],"
                                + "'having':{'field':'gmv_yoy','op':'gte','value':1},"
                                + "'time':{'range':{'relative':'last_month'},'compare':['yoy']},"
                                + "'order_by':[{'field':'gmv_yoy','desc':true}],'limit':10}"
                        },
                        new String[] {
                            "bottom_ranks",
                            "{'metrics':['gmv'],'derived':[{'name':'gmv_rank_bottom','expr':'rank_bottom(gmv)'}],"
                                + "'dimensions':['province'],"
                                + "'having':{'field':'gmv_rank_bottom','op':'lt','value':0.1},"
                                + "'time':{'range':{'relative':'last_week'}},"
                                + "'order_by':[{'field':'gmv','desc':false}]}"
                        },
                        new String[] {
                            "workdays_only",
                            "{'metrics':['gmv','order_cnt'],'dimensions':['province'],"
                                + "'time':{'range':{'relative':'last_month'},'compare':['mom'],'days':'workday'}}"
                        },
                        new String[] {
                            "days_off_with_last_value",
                            "{'metrics':['stock_qty'],'time':{'grain':'week',"
                                    + "'range':{'relative':'last_n_weeks','n':2},'days':'offday'}}"
                        },
                        new String[] {
                            "holiday_against_last_year",
                            "{'metrics':['gmv'],'derived':[{'name':'gmv_daily','expr':'daily(gmv)'}],"
                                + "'time':{'range':{'start':'2026-10-01','end':'2026-10-07',"
                                + "'last_year':{'start':'2025-10-01','end':'2025-10-08'}},'compare':['yoy']}}"
                        },
                        new String[] {
                            "explicit_old_caliber",
                            "{'metrics':[{'metric':'pay_cvr','caliber':'pay_cvr@v1'}],"
                                    + "'time':{'range':{'start':'2026-11-01','end':'2026-11-30'}}}"
                        });
        return Stream.of(
                        "h2", "postgres", "mysql", "starrocks", "sqlserver", "clickhouse", "oracle")
                .flatMap(d -> queries.stream().map(q -> Arguments.of(d, q[0], q[1])));
    }

    @ParameterizedTest(name = "{0}/{1}")
    @MethodSource("cases")
    void matchesGolden(String dialect, String name, String query) throws IOException {
        SemanticModel model = withDialect(F.semantics.current(), dialect);
        CompiledQuery c =
                F.compiler.compile(
                        Q.of(query),
                        model,
                        DemoModel.supplyAnalyst("alice", "华东", "华南"),
                        new SemanticCompiler.Limits(1000, 10000));
        String actual = render(c);
        Path file = GOLDEN.resolve(dialect).resolve(name + ".sql");
        if (Boolean.getBoolean("golden.update") || !Files.exists(file)) {
            Files.createDirectories(file.getParent());
            Files.writeString(file, actual, StandardCharsets.UTF_8);
        }
        assertThat(actual)
                .isEqualTo(Files.readString(file, StandardCharsets.UTF_8).replace("\r\n", "\n"));
    }

    static SemanticModel withDialect(SemanticModel model, String dialect) {
        DataSource ds = model.dataSource("warehouse").orElseThrow();
        return model.toBuilder()
                .version(model.version())
                .dataSources(List.of(new DataSource(ds.key(), dialect, ds.description())))
                .build();
    }

    private static String render(CompiledQuery c) {
        String sql =
                c.sql()
                        .replace(" UNION ALL ", "\n  UNION ALL\n")
                        .replace("), ", "),\n")
                        .replace(" SELECT ", "\nSELECT ");
        return "-- params: "
                + c.params()
                + "\n-- columns: "
                + c.columns().stream().map(x -> x.name()).toList()
                + "\n-- warnings: "
                + c.warnings()
                + "\n"
                + sql
                + "\n";
    }
}
