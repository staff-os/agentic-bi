package io.staffos.modeling;

import io.staffos.datasource.TableMeta;
import io.staffos.language.Vocabulary;
import io.staffos.modeling.DatasetSpec.FieldSpec;
import io.staffos.modeling.DatasetSpec.MetricSpec;
import io.staffos.semantic.model.CountUnit;
import io.staffos.semantic.model.Enums.AggFunction;
import java.util.Arrays;
import java.util.Locale;
import java.util.regex.Pattern;

/** 逐个对象的用时或用量不能按明细行求和，也不能把已经平均的数值再自动平均。 */
final class PerUnitMeasure {
    private static final Vocabulary TERMS = Vocabulary.of("measures");

    private static final Pattern DISTRIBUTED =
            Pattern.compile(
                    "每(?:一)?[\\p{IsHan}A-Za-z]|(?:^|[，,；;：:=])(?:按)?单(?!位|据|号)[\\p{IsHan}A-Za-z]|"
                            + TERMS.rx("per_unit.distributed")
                            + "|"
                            + TERMS.rx("per_unit.numerator")
                            + "[/／每]|"
                            + "(?:^|_)"
                            + TERMS.rx("per_unit.distributed_word")
                            + "(?:_|$)");
    private static final Pattern DURATION =
            Pattern.compile(
                    TERMS.rx("per_unit.duration")
                            + "|(?:^|_)"
                            + TERMS.rx("per_unit.duration_word")
                            + "(?:_|$)");

    private PerUnitMeasure() {}

    static boolean limited(FieldSpec field, String header, String name, String unit) {
        String[] parts = {header, field.name(), field.column(), field.description(), name};
        boolean perItem = false;
        boolean time = TERMS.is("per_unit.time", unit);
        for (var part : parts) {
            String text = part.strip().toLowerCase(Locale.ROOT);
            perItem |= DISTRIBUTED.matcher(text).find() || unitInside(text);
            time |= DURATION.matcher(text).find();
        }
        return perItem
                && (time || TERMS.terms("per_unit.suffix").stream().anyMatch(name::endsWith));
    }

    /** 量词前还能有对象修饰语。只检查“单”后的计量词，避免把名称末尾的“单”当成单位分母。 */
    private static boolean unitInside(String text) {
        for (int i = text.indexOf('单');
                i >= 0 && i + 1 < text.length();
                i = text.indexOf('单', i + 1)) {
            if (CountUnit.recognized(text.substring(i + 1, i + 2))) {
                return true;
            }
        }
        return false;
    }

    /** 不用客户端传入的可加性标记作为凭据。比率两侧使用的原始聚合也必须逐项复核。 */
    static boolean invalidSum(DatasetSpec draft, TableMeta table, MetricSpec metric) {
        return Arrays.asList(metric.aggregation(), metric.numerator(), metric.denominator())
                .stream()
                .filter(a -> a != null && a.function() == AggFunction.SUM)
                .map(a -> draft.field(a.field()))
                .flatMap(java.util.Optional::stream)
                .anyMatch(f ->
                        !f.calculated()
                                && f.alias().equals(draft.base().alias())
                                && limited(
                                        f,
                                        UnitClaims.header(table, f),
                                        FileMeasure.split(f.name()).name(),
                                        metric.unit()));
    }
}
