package io.staffos.semantic.model;

import static org.assertj.core.api.Assertions.assertThat;

import io.staffos.semantic.model.Enums.Additivity;
import io.staffos.semantic.model.Enums.AggFunction;
import io.staffos.semantic.model.Enums.CaliberStatus;
import io.staffos.semantic.model.Enums.DatasetType;
import io.staffos.semantic.model.NonAdditiveSpec.WindowChoice;
import java.lang.reflect.RecordComponent;
import java.time.LocalDate;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * 口径和数据集逐字段复制时只能改动方法声明的那几项。新增字段后先在样例中填值，漏带的复制方法会在这里失败。
 */
class RecordCopiesTest {
    private static final LocalDate DAY = LocalDate.of(2026, 1, 2);
    private static final MetricCaliber CALIBER =
            new MetricCaliber(
                    "stock@v1",
                    "stock",
                    1,
                    "ds",
                    new Aggregation(AggFunction.SUM, "qty"),
                    new Aggregation(AggFunction.SUM, "top"),
                    new Aggregation(AggFunction.SUM, "bottom"),
                    List.of(new FieldFilter("kind", "eq", List.of("a"))),
                    "dt",
                    Additivity.SEMI_ADDITIVE,
                    "期末",
                    DAY,
                    DAY.plusDays(1),
                    CaliberStatus.ACTIVE,
                    "ada",
                    "a / b",
                    "stock@v0",
                    new NonAdditiveSpec("dt", WindowChoice.MAX, List.of("kind")),
                    new ConversionSpec(
                            "visits",
                            "orders",
                            ConversionSpec.MatchMode.DIMENSION,
                            "user",
                            "visit_order",
                            ConversionSpec.CalcMode.RATE,
                            ConversionSpec.WindowType.WINDOW,
                            7,
                            "day"));
    private static final Dataset DATASET =
            new Dataset(
                    "ds",
                    "库存",
                    "supply",
                    DatasetType.STAR,
                    "日",
                    "warehouse",
                    "stock",
                    "i",
                    List.of(
                            new Dataset.Join(
                                    "region",
                                    "r",
                                    "i.id = r.id",
                                    Enums.Cardinality.MANY_TO_ONE,
                                    Enums.JoinType.LEFT,
                                    null,
                                    List.of())),
                    "dt",
                    "T+1",
                    List.of(
                            new Dataset.DatasetField(
                                    "dt",
                                    "i.dt",
                                    "date",
                                    Enums.SemanticType.TIME,
                                    0,
                                    null,
                                    "",
                                    List.of("i"),
                                    List.of())),
                    "SELECT 1",
                    new TableFamily(
                            List.of(new TimePartitionBinding("stock", null, null, null)),
                            List.of("dt")),
                    List.of(new FieldFilter("dt", "is_null", List.of(false))));

    @Test
    void caliberCopiesKeepEveryOtherField() {
        everyFieldIsSet(CALIBER);
        assertThat(changed(CALIBER, CALIBER.withStatus(CaliberStatus.RETIRED, "sam")))
                .containsExactlyInAnyOrder("status", "approver");
        assertThat(changed(CALIBER, CALIBER.effective(DAY.plusDays(9), "stock@v9")))
                .containsExactlyInAnyOrder("effectiveFrom", "replaces");
        assertThat(changed(CALIBER, CALIBER.asVersion(2, CaliberStatus.REVIEW, "调整")))
                .containsExactlyInAnyOrder("id", "version", "status", "scenario");
        assertThat(changed(CALIBER, CALIBER.nextDraft(2, List.of(), "调整")))
                .containsExactlyInAnyOrder(
                        "id",
                        "version",
                        "filters",
                        "scenario",
                        "effectiveFrom",
                        "effectiveTo",
                        "status",
                        "approver",
                        "replaces");
    }

    @Test
    void theContentSignatureCoversTheWindow() {
        var other =
                new MetricCaliber(
                        CALIBER.id(),
                        CALIBER.metric(),
                        CALIBER.version(),
                        CALIBER.dataset(),
                        CALIBER.aggregation(),
                        CALIBER.numerator(),
                        CALIBER.denominator(),
                        CALIBER.filters(),
                        CALIBER.timeField(),
                        CALIBER.additivity(),
                        CALIBER.scenario(),
                        CALIBER.effectiveFrom(),
                        CALIBER.effectiveTo(),
                        CALIBER.status(),
                        CALIBER.approver(),
                        CALIBER.expression(),
                        CALIBER.replaces(),
                        new NonAdditiveSpec("dt", WindowChoice.MIN, List.of("kind")),
                        CALIBER.conversion());
        assertThat(other.contentSignature()).isNotEqualTo(CALIBER.contentSignature());
    }

    @Test
    void datasetCopiesKeepEveryOtherField() {
        everyFieldIsSet(DATASET);
        assertThat(changed(DATASET, DATASET.withBaseSql("SELECT 2"))).containsExactly("baseSql");
        assertThat(changed(DATASET, DATASET.withFields(List.of()))).containsExactly("fields");
    }

    /** 样例中留空的字段无法证明被带上，新增字段时必须在这里补值。 */
    private static void everyFieldIsSet(Record sample) {
        for (RecordComponent c : sample.getClass().getRecordComponents()) {
            Object value = read(c, sample);
            assertThat(value).as(c.getName()).isNotNull();
            if (value instanceof Collection<?> list) {
                assertThat(list).as(c.getName()).isNotEmpty();
            }
        }
    }

    private static Set<String> changed(Record before, Record after) {
        Set<String> out = new LinkedHashSet<>();
        for (RecordComponent c : before.getClass().getRecordComponents()) {
            if (!Objects.equals(read(c, before), read(c, after))) {
                out.add(c.getName());
            }
        }
        return out;
    }

    private static Object read(RecordComponent c, Record from) {
        try {
            return c.getAccessor().invoke(from);
        } catch (ReflectiveOperationException e) {
            throw new AssertionError(e);
        }
    }
}
