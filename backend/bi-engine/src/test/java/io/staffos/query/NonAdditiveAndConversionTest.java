package io.staffos.query;

import static org.assertj.core.api.Assertions.assertThat;

import io.staffos.common.Scope;
import io.staffos.query.acl.DatasetPolicies;
import io.staffos.query.compile.CompiledQuery;
import io.staffos.query.compile.ConversionCompiler;
import io.staffos.query.compile.Dialect;
import io.staffos.query.compile.SemanticCompiler;
import io.staffos.query.demo.DemoModel;
import io.staffos.query.protocol.QueryParser;
import io.staffos.query.protocol.SemanticQuery;
import io.staffos.query.time.ResolvedTime.Period;
import io.staffos.semantic.model.ConversionSpec;
import io.staffos.semantic.model.ConversionSpec.CalcMode;
import io.staffos.semantic.model.ConversionSpec.MatchMode;
import io.staffos.semantic.model.ConversionSpec.WindowType;
import io.staffos.semantic.model.Enums.Additivity;
import io.staffos.semantic.model.Enums.CaliberStatus;
import io.staffos.semantic.model.MetricCaliber;
import io.staffos.semantic.model.NonAdditiveSpec;
import io.staffos.semantic.model.NonAdditiveSpec.WindowChoice;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;

/** 验证精细化半累加窗口（NonAdditiveSpec）与漏斗转化指标（ConversionSpec）的确定性编译。 */
class NonAdditiveAndConversionTest {
    private static final Scope ROOT = DemoModel.admin("root");

    @Test
    void compilesNonAdditiveWindowGroupingsWithRowNumber() {
        QueryFixture f =
                new QueryFixture(
                        DatasetPolicies.NONE,
                        model -> {
                            MetricCaliber orig = model.caliber("stock_qty@v1").orElseThrow();
                            var ds = model.dataset(orig.dataset()).orElseThrow();
                            String groupField =
                                    ds.fields().stream()
                                            .filter(fld ->
                                                    !fld.calculated()
                                                            && ds.baseAlias().equals(fld.alias())
                                                            && !fld.key().equals("dt"))
                                            .findFirst()
                                            .orElseThrow()
                                            .key();
                            MetricCaliber upgraded =
                                    new MetricCaliber(
                                            orig.id(),
                                            orig.metric(),
                                            orig.version(),
                                            orig.dataset(),
                                            orig.aggregation(),
                                            orig.numerator(),
                                            orig.denominator(),
                                            orig.filters(),
                                            orig.timeField(),
                                            Additivity.SEMI_ADDITIVE,
                                            orig.scenario(),
                                            orig.effectiveFrom(),
                                            orig.effectiveTo(),
                                            orig.status(),
                                            orig.approver(),
                                            orig.expression(),
                                            orig.replaces(),
                                            new NonAdditiveSpec(
                                                    "dt", WindowChoice.MAX, List.of(groupField)),
                                            null);
                            return model.toBuilder().putCaliber(upgraded).build();
                        });

        SemanticQuery q =
                new QueryParser()
                        .parse(
                                """
                                {
                                  "version": "semq/v1",
                                  "metrics": [{"metric": "stock_qty"}],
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
                .contains("DENSE_RANK() OVER (PARTITION BY ")
                .contains("ORDER BY i.dt DESC) AS bi_na_rn")
                .contains("WHERE bi_na_win.bi_na_rn = 1");

        // Latest-snapshot mode without explicit time range must let NonAdditiveSql rank partitions
        // instead of applying global SnapshotDay.restrict.
        SemanticQuery latestQ =
                new QueryParser()
                        .parse(
                                """
                                {
                                  "version": "semq/v1",
                                  "metrics": [{"metric": "stock_qty"}]
                                }
                                """);
        CompiledQuery latestCompiled =
                f.compiler.compile(
                        latestQ,
                        f.semantics.current(ROOT),
                        ROOT,
                        new SemanticCompiler.Limits(1000, 10000, false));
        assertThat(latestCompiled.sql())
                .contains("DENSE_RANK() OVER (PARTITION BY ")
                .doesNotContain("= (SELECT MAX(");
    }

    @Test
    void separatesDifferentNonAdditiveWindowsAndPreservesTimeBucketsAndRowFilters() {
        QueryFixture f =
                new QueryFixture(
                        DatasetPolicies.NONE,
                        model -> {
                            MetricCaliber orig = model.caliber("stock_qty@v1").orElseThrow();
                            var ds = model.dataset(orig.dataset()).orElseThrow();
                            String groupField =
                                    ds.fields().stream()
                                            .filter(fld ->
                                                    !fld.calculated()
                                                            && ds.baseAlias().equals(fld.alias())
                                                            && !fld.key().equals("dt"))
                                            .findFirst()
                                            .orElseThrow()
                                            .key();
                            MetricCaliber closing =
                                    new MetricCaliber(
                                            orig.id(),
                                            orig.metric(),
                                            orig.version(),
                                            orig.dataset(),
                                            orig.aggregation(),
                                            orig.numerator(),
                                            orig.denominator(),
                                            orig.filters(),
                                            orig.timeField(),
                                            Additivity.SEMI_ADDITIVE,
                                            orig.scenario(),
                                            orig.effectiveFrom(),
                                            orig.effectiveTo(),
                                            orig.status(),
                                            orig.approver(),
                                            orig.expression(),
                                            orig.replaces(),
                                            new NonAdditiveSpec(
                                                    "dt", WindowChoice.MAX, List.of(groupField)),
                                            null);
                            var baseStock = model.metric("stock_qty").orElseThrow();
                            var openingMetric =
                                    new io.staffos.semantic.model.Metric(
                                            "opening_stock_qty",
                                            "期初库存",
                                            List.of(),
                                            "期初库存",
                                            baseStock.domain(),
                                            baseStock.type(),
                                            baseStock.unit(),
                                            baseStock.format(),
                                            baseStock.polarity(),
                                            "opening_stock_qty@v1",
                                            "admin",
                                            List.of(),
                                            false);
                            MetricCaliber opening =
                                    new MetricCaliber(
                                            "opening_stock_qty@v1",
                                            "opening_stock_qty",
                                            1,
                                            orig.dataset(),
                                            orig.aggregation(),
                                            null,
                                            null,
                                            orig.filters(),
                                            orig.timeField(),
                                            Additivity.SEMI_ADDITIVE,
                                            "期初",
                                            orig.effectiveFrom(),
                                            orig.effectiveTo(),
                                            CaliberStatus.ACTIVE,
                                            "admin",
                                            null,
                                            null,
                                            new NonAdditiveSpec(
                                                    "dt", WindowChoice.MIN, List.of(groupField)),
                                            null);
                            return model.toBuilder()
                                    .putCaliber(closing)
                                    .putMetric(openingMetric)
                                    .putCaliber(opening)
                                    .build();
                        });

        SemanticQuery q =
                new QueryParser()
                        .parse(
                                """
                                {
                                  "version": "semq/v1",
                                  "metrics": [{"metric": "stock_qty"}, {"metric": "opening_stock_qty"}],
                                  "time": {"range": {"relative": "last_quarter"}, "grain": "month"}
                                }
                                """);
        CompiledQuery compiled =
                f.compiler.compile(
                        q,
                        f.semantics.current(ROOT),
                        ROOT,
                        new SemanticCompiler.Limits(1000, 10000, false));
        assertThat(compiled.sql())
                .contains("ORDER BY i.dt DESC) AS bi_na_rn")
                .contains("ORDER BY i.dt ASC) AS bi_na_rn")
                .contains("UNION ALL");
    }

    @Test
    void compilesConversionMetricThroughNormalSemQPipeline() {
        QueryFixture f =
                new QueryFixture(
                        DatasetPolicies.NONE,
                        model -> {
                            var baseOrd = model.metric("order_cnt").orElseThrow();
                            var convMetric =
                                    new io.staffos.semantic.model.Metric(
                                            "order_to_refund_rate",
                                            "下单退款转化率",
                                            List.of(),
                                            "7日转化率",
                                            baseOrd.domain(),
                                            baseOrd.type(),
                                            "%",
                                            "0.0%",
                                            baseOrd.polarity(),
                                            "order_to_refund_rate@v1",
                                            "admin",
                                            List.of(),
                                            false);
                            MetricCaliber convCaliber =
                                    new MetricCaliber(
                                            "order_to_refund_rate@v1",
                                            "order_to_refund_rate",
                                            1,
                                            "ds_trade",
                                            null,
                                            null,
                                            null,
                                            List.of(),
                                            "dt",
                                            Additivity.NON_ADDITIVE,
                                            "7日转化率",
                                            null,
                                            null,
                                            CaliberStatus.ACTIVE,
                                            "admin",
                                            null,
                                            null,
                                            null,
                                            new ConversionSpec(
                                                    "order_cnt",
                                                    "refund_amount",
                                                    MatchMode.DIMENSION,
                                                    "channel",
                                                    null,
                                                    CalcMode.RATE,
                                                    WindowType.WINDOW,
                                                    7,
                                                    "day"));
                            return model.toBuilder()
                                    .putMetric(convMetric)
                                    .putCaliber(convCaliber)
                                    .build();
                        });

        SemanticQuery q =
                new QueryParser()
                        .parse(
                                """
                                {
                                  "version": "semq/v1",
                                  "metrics": [{"metric": "order_to_refund_rate"}],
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
                .contains("WITH bi_base AS (")
                .contains("bi_conv AS (")
                .contains("COUNT(DISTINCT c.bi_conv_key)");
        assertThat(compiled.qualityTargets()).hasSize(1);
        var periods = compiled.qualityTargets().getFirst().periods();
        assertThat(periods).hasSize(2);
        assertThat(periods.get(1).end()).isEqualTo(periods.get(0).end().plusDays(7));
    }

    @Test
    void compilesConversionMetricWithWindowAndRateCalculation() {
        QueryFixture f = new QueryFixture();
        MetricCaliber convCaliber =
                new MetricCaliber(
                        "order_to_refund_rate@v1",
                        "order_to_refund_rate",
                        1,
                        "ds_trade",
                        null,
                        null,
                        null,
                        List.of(),
                        "dt",
                        Additivity.NON_ADDITIVE,
                        "7日转化率",
                        null,
                        null,
                        CaliberStatus.ACTIVE,
                        "admin",
                        null,
                        null,
                        null,
                        new ConversionSpec(
                                "order_cnt",
                                "refund_amount",
                                MatchMode.DIMENSION,
                                "channel",
                                null,
                                CalcMode.RATE,
                                WindowType.WINDOW,
                                7,
                                "day"));

        var compiled =
                ConversionCompiler.compile(
                        f.semantics.current(ROOT),
                        ROOT,
                        convCaliber,
                        new Period(LocalDate.of(2026, 12, 7), LocalDate.of(2026, 12, 13)),
                        f.permissions,
                        Dialect.H2);
        assertThat(compiled.sql())
                .contains("WITH bi_base AS (")
                .contains("bi_conv AS (")
                .contains("IS NOT NULL")
                .contains("COUNT(DISTINCT c.bi_conv_key)")
                .contains("NULLIF(CAST(COUNT(DISTINCT b.bi_conv_key)")
                .contains("DATEADD(DAY, 7, b.bi_conv_ts)");
        assertThat(compiled.baseDataset()).isEqualTo("ds_trade");
        assertThat(compiled.conversionDataset()).isEqualTo("ds_trade");

        MetricCaliber monthConv =
                new MetricCaliber(
                        convCaliber.id(),
                        convCaliber.metric(),
                        1,
                        "ds_trade",
                        null,
                        null,
                        null,
                        List.of(),
                        "dt",
                        Additivity.NON_ADDITIVE,
                        "月度转化率",
                        null,
                        null,
                        CaliberStatus.ACTIVE,
                        "admin",
                        null,
                        null,
                        null,
                        new ConversionSpec(
                                "order_cnt",
                                "refund_amount",
                                MatchMode.DIMENSION,
                                "channel",
                                null,
                                CalcMode.RATE,
                                WindowType.WINDOW,
                                1,
                                "month"));
        var pg =
                ConversionCompiler.compile(
                        f.semantics.current(ROOT),
                        ROOT,
                        monthConv,
                        new Period(LocalDate.of(2026, 2, 1), LocalDate.of(2026, 2, 28)),
                        f.permissions,
                        Dialect.POSTGRES);
        assertThat(pg.sql()).contains("INTERVAL '1 month'");
        var oracle =
                ConversionCompiler.compile(
                        f.semantics.current(ROOT),
                        ROOT,
                        monthConv,
                        new Period(LocalDate.of(2026, 2, 1), LocalDate.of(2026, 2, 28)),
                        f.permissions,
                        Dialect.ORACLE);
        assertThat(oracle.sql()).contains("ADD_MONTHS(b.bi_conv_ts, 1)");
    }
}
