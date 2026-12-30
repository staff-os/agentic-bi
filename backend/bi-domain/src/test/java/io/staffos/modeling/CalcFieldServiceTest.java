package io.staffos.modeling;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.staffos.common.BiException;
import io.staffos.datasource.TablePreview;
import io.staffos.modeling.DatasetSpec.AggSpec;
import io.staffos.modeling.DatasetSpec.Calc;
import io.staffos.modeling.DatasetSpec.DimensionSpec;
import io.staffos.modeling.DatasetSpec.FieldSpec;
import io.staffos.modeling.DatasetSpec.Group;
import io.staffos.modeling.DatasetSpec.MetricSpec;
import io.staffos.modeling.ModelingService.CreateRequest;
import io.staffos.query.protocol.SemanticQuery;
import io.staffos.query.protocol.TimeSpec;
import io.staffos.query.result.QueryResult;
import io.staffos.semantic.model.Enums.Additivity;
import io.staffos.semantic.model.Enums.AggFunction;
import io.staffos.semantic.model.Enums.DimensionType;
import io.staffos.semantic.model.Enums.Polarity;
import io.staffos.semantic.model.Enums.SemanticType;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class CalcFieldServiceTest {
    private final ModelingFixture fx = new ModelingFixture();

    @AfterEach
    void close() {
        fx.close();
    }

    private static final FieldSpec ENGAGED =
            new FieldSpec(
                    "engaged",
                    "f",
                    "",
                    "",
                    SemanticType.MEASURE,
                    "有效访客数",
                    "",
                    0,
                    false,
                    null,
                    false,
                    Calc.expression("[访客数] - [跳出访客数]"));

    private static final FieldSpec CHANNEL_CAT =
            new FieldSpec(
                    "channel_cat",
                    "f",
                    "",
                    "",
                    SemanticType.DIMENSION,
                    "渠道大类",
                    "",
                    0,
                    false,
                    "channel_cat",
                    false,
                    new Calc(
                            Calc.GROUP,
                            null,
                            "channel",
                            "values",
                            List.of(
                                    new Group("内容", List.of("直播", "推荐")),
                                    new Group("搜索", List.of("搜索"))),
                            List.of(),
                            "其他"));

    private static final FieldSpec PHONE_TAIL =
            new FieldSpec(
                    "phone_tail",
                    "f",
                    "",
                    "",
                    SemanticType.DIMENSION,
                    "手机尾号",
                    "",
                    0,
                    true,
                    null,
                    false,
                    Calc.expression("RIGHT([visitor_phone], 4)"));

    private static final MetricSpec ENGAGED_TOTAL =
            new MetricSpec(
                    "engaged_total",
                    "有效访客总数",
                    List.of(),
                    "",
                    new AggSpec(AggFunction.SUM, "engaged"),
                    null,
                    null,
                    List.of(),
                    Additivity.ADDITIVE,
                    "人",
                    "number",
                    Polarity.HIGHER_BETTER,
                    null);

    private DatasetRecord created() {
        return fx.service.create(
                ModelingFixture.TENANT,
                "sam",
                new CreateRequest(
                        "traffic_daily", "流量渠道日汇总", null, "trade", "warehouse", "fct_traffic_di"));
    }

    /** The traffic dataset with a calculated measure, a group dimension and a metric, saved. */
    private DatasetRecord modeled() {
        DatasetRecord r = created();
        List<FieldSpec> fields = new ArrayList<>(r.draft().fields());
        fields.addAll(List.of(ENGAGED, CHANNEL_CAT, PHONE_TAIL));
        List<DimensionSpec> dims = new ArrayList<>(r.draft().dimensions());
        dims.add(
                new DimensionSpec(
                        "channel_cat",
                        "渠道大类",
                        List.of("渠道类型"),
                        DimensionType.NORMAL,
                        null,
                        List.of()));
        DatasetSpec draft = r.draft().withModel(r.draft().joins(), fields, dims);
        draft =
                new DatasetSpec(
                        draft.key(),
                        draft.name(),
                        draft.description(),
                        draft.domain(),
                        draft.dataSource(),
                        draft.grain(),
                        draft.freshnessSla(),
                        draft.base(),
                        draft.joins(),
                        draft.timeField(),
                        draft.fields(),
                        draft.dimensions(),
                        List.of(ENGAGED_TOTAL),
                        List.of(),
                        List.of());
        return fx.service.save(ModelingFixture.TENANT, "sam", "traffic_daily", draft, r.version());
    }

    @Test
    void aCheckGivesTheTypeAndSampleValuesOrTheError() {
        DatasetSpec draft = created().draft();
        CalcFieldService calc = fx.service.calculated();

        CalcFieldService.CalcCheck ok =
                calc.check(
                        ModelingFixture.TENANT,
                        "traffic_daily",
                        draft,
                        ENGAGED,
                        ModelingFixture.SAM);
        assertThat(ok.type()).isEqualTo("数字");
        assertThat(ok.samples()).isNotEmpty().hasSizeLessThanOrEqualTo(CalcFieldService.SAMPLES);
        assertThat(ok.issues()).isEmpty();

        FieldSpec wrong =
                new FieldSpec(
                        "bad",
                        "f",
                        "",
                        "",
                        SemanticType.MEASURE,
                        "错的",
                        "",
                        0,
                        false,
                        null,
                        false,
                        Calc.expression("SUM([访客数])"));
        CalcFieldService.CalcCheck bad =
                calc.check(
                        ModelingFixture.TENANT, "traffic_daily", draft, wrong, ModelingFixture.SAM);
        assertThat(bad.type()).isEmpty();
        assertThat(bad.issues())
                .singleElement()
                .extracting(Issue::message)
                .asString()
                .contains("聚合请新建指标");

        CalcFieldService.CalcCheck secret =
                calc.check(
                        ModelingFixture.TENANT,
                        "traffic_daily",
                        draft,
                        PHONE_TAIL,
                        ModelingFixture.SAM);
        assertThat(secret.sensitivity()).isEqualTo(3);
        assertThat(secret.masked()).isTrue();
        assertThat(secret.samples()).isEmpty();
        CalcFieldService.CalcCheck asAdmin =
                calc.check(
                        ModelingFixture.TENANT,
                        "traffic_daily",
                        draft,
                        PHONE_TAIL,
                        ModelingFixture.ADMIN);
        assertThat(asAdmin.samples()).allMatch(s -> s.length() == 4);

        assertThatThrownBy(() ->
                        calc.check(
                                ModelingFixture.TENANT,
                                "traffic_daily",
                                draft,
                                draft.field("channel").orElseThrow(),
                                ModelingFixture.SAM))
                .isInstanceOf(BiException.class)
                .hasMessageContaining("不是计算字段");
    }

    @Test
    void groupPreviewCountsRowsPerGroupAndValuesCanBeCollected() {
        DatasetRecord r = modeled();
        DatasetSpec draft = r.draft();
        List<CalcFieldService.GroupCount> groups =
                fx.service
                        .calculated()
                        .groups(
                                ModelingFixture.TENANT,
                                "traffic_daily",
                                draft,
                                CHANNEL_CAT,
                                ModelingFixture.ADMIN);
        assertThat(groups)
                .extracting(CalcFieldService.GroupCount::group)
                .containsExactlyInAnyOrder("内容", "搜索", "其他");
        assertThat(groups.get(0).group()).isEqualTo("内容");
        assertThat(groups).allMatch(g -> g.rows() > 0);

        assertThatThrownBy(() ->
                        fx.service
                                .calculated()
                                .groups(
                                        ModelingFixture.TENANT,
                                        "traffic_daily",
                                        draft,
                                        ENGAGED,
                                        ModelingFixture.SAM))
                .hasMessageContaining("不是分组字段");

        ModelingService.CollectedValues values =
                fx.service.collectValues(
                        ModelingFixture.TENANT,
                        "traffic_daily",
                        r.draft(),
                        "channel_cat",
                        ModelingFixture.SAM);
        assertThat(values.values())
                .extracting(v -> v.value())
                .containsExactlyInAnyOrder("内容", "搜索", "其他");
        assertThat(values.truncated()).isFalse();
    }

    @Test
    void publishedCalculatedFieldsAreAskedAboutLikeColumnsAndKeepTheirExpression() {
        DatasetRecord saved = modeled();
        ModelingService.Validation v =
                fx.service.validate(ModelingFixture.TENANT, "traffic_daily", null);
        assertThat(v.issues()).filteredOn(Issue::blocking).isEmpty();
        assertThat(v.issues()).extracting(Issue::message).contains("引用的字段敏感级别更高，发布后「手机尾号」按级别 3 处理");

        fx.service.publish(ModelingFixture.TENANT, "sam", "traffic_daily", saved.version());
        assertThat(fx.semantics.current().dataset("traffic_daily").orElseThrow().field("engaged"))
                .hasValueSatisfying(
                        f -> assertThat(f.expr()).isEqualTo("(f.visitor_cnt - f.bounce_cnt)"));

        SemanticQuery byGroup =
                new SemanticQuery(
                        SemanticQuery.VERSION,
                        null,
                        List.of(SemanticQuery.MetricRef.of("engaged_total")),
                        List.of(),
                        List.of(SemanticQuery.DimensionRef.of("channel_cat")),
                        null,
                        null,
                        new TimeSpec(
                                null,
                                null,
                                TimeSpec.TimeRange.relative("last_week", null),
                                List.of(),
                                null,
                                null),
                        List.of(),
                        100,
                        null);
        QueryResult result = fx.queries.execute(byGroup, ModelingFixture.ADMIN);
        assertThat(result.sql()).contains("CASE WHEN f.channel IN ('直播', '推荐') THEN '内容'");
        assertThat(result.sql()).contains("SUM((f.visitor_cnt - f.bounce_cnt))");
        assertThat(result.rows()).hasSize(3);
        assertThat(result.rows())
                .allMatch(row -> ((Number) row.get("engaged_total")).longValue() > 0);

        ModelingService.View published = fx.service.get(ModelingFixture.TENANT, "traffic_daily");
        FieldSpec changed =
                new FieldSpec(
                        "engaged",
                        "f",
                        "",
                        "",
                        SemanticType.MEASURE,
                        "有效访客数",
                        "",
                        0,
                        false,
                        null,
                        false,
                        Calc.expression("[访客数]"));
        DatasetSpec edited = published.draft().withField(changed);
        fx.service.save(
                ModelingFixture.TENANT, "sam", "traffic_daily", edited, published.version());
        assertThat(fx.service.validate(ModelingFixture.TENANT, "traffic_daily", null).issues())
                .filteredOn(Issue::blocking)
                .extracting(Issue::message)
                .anyMatch(m -> m.contains("表达式不能再修改"));
    }

    @Test
    void previewsShowCalculatedFieldsWithTheirMask() {
        DatasetRecord r = modeled();
        DatasetSpec shown =
                r.draft()
                        .withField(
                                new FieldSpec(
                                        "phone_tail",
                                        "f",
                                        "",
                                        "",
                                        SemanticType.DIMENSION,
                                        "手机尾号",
                                        "",
                                        3,
                                        false,
                                        "phone_tail",
                                        false,
                                        Calc.expression("RIGHT([visitor_phone], 4)")));
        List<DimensionSpec> dims = new ArrayList<>(shown.dimensions());
        dims.add(
                new DimensionSpec(
                        "phone_tail", "手机尾号", List.of(), DimensionType.NORMAL, null, List.of()));
        shown = shown.withDimensions(dims);
        TablePreview p =
                fx.service.preview(
                        ModelingFixture.TENANT, "traffic_daily", shown, ModelingFixture.SAM);
        assertThat(p.columns()).contains("engaged", "channel_cat", "phone_tail");
        assertThat(p.masked()).contains("phone_tail");
        int at = p.columns().indexOf("phone_tail");
        assertThat(p.rows()).allMatch(row -> TablePreview.MASK.equals(row.get(at)));
    }
}
