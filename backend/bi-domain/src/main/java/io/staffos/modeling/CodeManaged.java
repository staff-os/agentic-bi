package io.staffos.modeling;

import io.staffos.modeling.DatasetSpec.FieldSpec;
import io.staffos.modeling.DatasetSpec.JoinSpec;
import io.staffos.modeling.DatasetSpec.KeyPair;
import io.staffos.modeling.DatasetSpec.MetricSpec;
import io.staffos.modeling.DatasetSpec.TableRef;
import io.staffos.semantic.model.Dataset;
import io.staffos.semantic.model.Dataset.DatasetField;
import io.staffos.semantic.model.SemanticModel;
import io.staffos.semantic.model.TableFamily;
import java.util.ArrayList;
import java.util.List;
import org.jspecify.annotations.Nullable;

/** Shows datasets defined in YAML in the modeling screens, read-only. */
final class CodeManaged {

    private CodeManaged() {}

    /** A read-only draft for a YAML-defined dataset. */
    static DatasetSpec draft(SemanticModel model, Dataset ds) {
        List<FieldSpec> fields = new ArrayList<>();
        for (DatasetField f : ds.fields()) {
            String alias = f.alias();
            String column = f.expr().substring(f.expr().indexOf('.') + 1);
            fields.add(
                    new FieldSpec(
                            f.key(),
                            alias,
                            column,
                            f.dataType(),
                            f.semanticType(),
                            f.description(),
                            "",
                            f.sensitivity(),
                            false,
                            f.dimension(),
                            false,
                            null));
        }
        List<JoinSpec> joins = new ArrayList<>();
        for (Dataset.Join j : ds.joins()) {
            List<KeyPair> keys = new ArrayList<>();
            for (String eq : j.on().split(" AND ")) {
                String[] sides = eq.split(" = ");
                keys.add(
                        new KeyPair(
                                sides[0].substring(sides[0].indexOf('.') + 1),
                                sides[1].substring(sides[1].indexOf('.') + 1)));
            }
            joins.add(new JoinSpec(j.table(), j.alias(), j.type(), j.cardinality(), keys));
        }
        List<MetricSpec> metrics = new ArrayList<>();
        for (var m : model.metrics()) {
            var c = model.caliber(String.valueOf(m.defaultCaliber()));
            if (c.isEmpty() || !c.get().dataset().equals(ds.key())) {
                continue;
            }
            var cal = c.get();
            metrics.add(
                    new MetricSpec(
                            m.key(),
                            m.name(),
                            m.synonyms(),
                            m.description(),
                            agg(cal.aggregation()),
                            agg(cal.numerator()),
                            agg(cal.denominator()),
                            cal.filters().stream()
                                    .map(f ->
                                            new DatasetSpec.FilterSpec(
                                                    f.field(),
                                                    f.op(),
                                                    f.values().stream()
                                                            .map(String::valueOf)
                                                            .toList()))
                                    .toList(),
                            cal.additivity(),
                            m.unit(),
                            m.format(),
                            m.polarity(),
                            null));
        }
        TableFamily family = ds.family();
        return new DatasetSpec(
                ds.key(),
                ds.name(),
                "",
                ds.domain(),
                ds.dataSource(),
                ds.grain(),
                ds.freshnessSla(),
                new TableRef(ds.baseTable(), ds.baseAlias(), ds.baseSql()),
                joins,
                ds.timeField(),
                fields,
                List.of(),
                metrics,
                family == null ? List.of() : family.segments(),
                List.of());
    }

    private static DatasetSpec.@Nullable AggSpec agg(
            io.staffos.semantic.model.@Nullable Aggregation a) {
        return a == null ? null : new DatasetSpec.AggSpec(a.fn(), a.field());
    }
}
