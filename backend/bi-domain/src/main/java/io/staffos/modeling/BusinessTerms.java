package io.staffos.modeling;

import io.staffos.common.Scope;
import io.staffos.datasource.DataSourceType;
import io.staffos.datasource.TableMeta;
import io.staffos.modeling.DatasetSpec.DimensionSpec;
import io.staffos.modeling.DatasetSpec.FieldSpec;
import io.staffos.modeling.DatasetSpec.MetricSpec;
import io.staffos.semantic.model.Enums.Additivity;
import io.staffos.semantic.model.Enums.AggFunction;
import io.staffos.semantic.model.Enums.SemanticType;
import io.staffos.semantic.model.SemanticModel;
import io.staffos.semantic.service.SemanticSearch;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** 目录内一次建立词义索引，以字段来源消歧；词义只随草稿签名与发布进入语义层。 */
final class BusinessTerms {
    private final Map<FieldSpec, List<String>> terms = new java.util.IdentityHashMap<>();
    private final Map<FieldSpec, List<String>> explicit = new java.util.IdentityHashMap<>();
    private final Map<String, Map<String, FieldSpec>> references = new HashMap<>();
    private final Map<String, String> measures = new HashMap<>();
    private final Set<String> occupied = new HashSet<>();

    BusinessTerms(List<PlanTable> tables, SemanticModel model, DataSourceType type, Scope scope) {
        if (type == DataSourceType.FILE) {
            return;
        }
        model.metrics().stream()
                .filter(m -> SemanticSearch.queryable(model, m, scope))
                .forEach(m -> reserve(m.name(), m.synonyms()));
        model.dimensions().stream()
                .filter(d -> SemanticSearch.visible(model, d.domain(), scope))
                .forEach(d -> reserve(d.name(), d.synonyms()));
        for (var table : tables) {
            if ((!table.status().equals("READY") && !table.lookup()) || table.versioned()) {
                continue;
            }
            var columns = new HashMap<String, TableMeta.Column>();
            table.table().columns().forEach(c -> columns.put(c.name(), c));
            for (var f : table.spec().fields()) {
                var c = columns.get(f.column());
                if (c == null
                        || !usable(f)
                        || f.sensitivity() > scope.clearance()
                        || ModelConcepts.sensitive(c)
                        || c.primaryKey()) {
                    continue;
                }
                boolean metric = f.role() == SemanticType.MEASURE;
                String label = MetricAliases.normalized(f.name());
                var gloss = BusinessGloss.read(c.remarks());
                var names = new LinkedHashSet<>(gloss.aliases());
                explicit.put(f, gloss.aliases());
                var words = BusinessGloss.words(c.name(), f.name(), metric);
                // 短单词还需有资料表角色和完整键支撑，普通短字段不提升为可用别名。
                words.stream()
                        .filter(w -> w.length() > 4 || AliasPolicy.compact(w) || table.lookup())
                        .forEach(names::add);
                if (table.lookup() && !metric) {
                    references
                            .computeIfAbsent(table.table().name(), ignored -> new HashMap<>())
                            .put(f.column(), f);
                } else if (metric) {
                    String source = table.spec().key() + "/" + f.key();
                    register(label, source);
                    names.forEach(n -> register(MetricAliases.normalized(n), source));
                }
                terms.put(f, List.copyOf(names));
            }
        }
    }

    private void reserve(String name, List<String> synonyms) {
        occupied.add(MetricAliases.normalized(name));
        synonyms.forEach(s -> occupied.add(MetricAliases.normalized(s)));
    }

    private static boolean usable(FieldSpec f) {
        return !f.hidden()
                && f.sensitivity() < 2
                && !f.suspectedSensitive()
                && !f.calculated()
                && (f.role() == SemanticType.MEASURE || f.role() == SemanticType.DIMENSION);
    }

    private void register(String label, String source) {
        measures.merge(label, source, (old, next) -> old.equals(next) ? old : "");
    }

    DatasetSpec enrich(
            DatasetSpec draft, PlanTable item, List<DatabasePlanner.ProposedTerm> evidence) {
        if (terms.isEmpty()) {
            return draft;
        }
        var names = new HashSet<>(occupied);
        var byField = new HashMap<String, FieldSpec>();
        var dims = new HashMap<String, FieldSpec>();
        bindings(draft, item, byField, dims);
        draft.dimensions().forEach(d -> hold(names, d.name(), d.synonyms()));
        draft.metrics().forEach(m -> hold(names, m.name(), m.synonyms()));
        var collisions = new HashMap<String, Integer>();
        byField.values()
                .forEach(f ->
                        terms.get(f).stream()
                                .map(MetricAliases::normalized)
                                .distinct()
                                .forEach(t -> collisions.merge(t, 1, Integer::sum)));
        collisions.forEach((w, n) -> {
            if (n > 1) {
                names.add(w);
            }
        });
        var metrics =
                draft.metrics().stream()
                        .map(m -> {
                            var agg = m.aggregation();
                            if (agg == null
                                    || agg.function() != AggFunction.SUM
                                    || m.additivity() != Additivity.ADDITIVE
                                    || !m.filters().isEmpty()
                                    || m.unit().isBlank()
                                    || m.ratio()) {
                                return m;
                            }
                            var f = byField.get(agg.field());
                            if (f == null || f.role() != SemanticType.MEASURE) {
                                return m;
                            }
                            var additions =
                                    terms.get(f).stream()
                                            .filter(t ->
                                                    (draft.key() + "/" + f.key())
                                                            .equals(
                                                                    measures.get(
                                                                            MetricAliases
                                                                                    .normalized(
                                                                                            t))))
                                            .toList();
                            var synonyms =
                                    append(f, m.name(), m.synonyms(), additions, names, evidence);
                            if (synonyms.equals(m.synonyms())) {
                                return m;
                            }
                            return new MetricSpec(
                                    m.key(),
                                    m.name(),
                                    synonyms,
                                    m.description(),
                                    agg,
                                    m.numerator(),
                                    m.denominator(),
                                    m.filters(),
                                    m.additivity(),
                                    m.unit(),
                                    m.format(),
                                    m.polarity(),
                                    m.fileEvidence());
                        })
                        .toList();
        var dimensions =
                draft.dimensions().stream()
                        .map(d -> {
                            var f = dims.get(d.key());
                            if (f == null || !f.name().equals(d.name())) {
                                return d;
                            }
                            var additions =
                                    terms.get(f).stream()
                                            .filter(t ->
                                                    !measures.containsKey(
                                                            MetricAliases.normalized(t)))
                                            .toList();
                            var synonyms =
                                    append(f, d.name(), d.synonyms(), additions, names, evidence);
                            return new DimensionSpec(
                                    d.key(), d.name(), synonyms, d.type(), d.parent(), d.values());
                        })
                        .toList();
        return draft.withMetrics(metrics).withDimensions(dimensions);
    }

    private static void hold(Set<String> names, String primary, List<String> existing) {
        names.add(MetricAliases.normalized(primary));
        existing.forEach(s -> names.add(MetricAliases.normalized(s)));
    }

    private List<String> append(
            FieldSpec field,
            String name,
            List<String> existing,
            List<String> additions,
            Set<String> names,
            List<DatabasePlanner.ProposedTerm> evidence) {
        var extra =
                additions.stream()
                        .filter(s -> names.add(MetricAliases.normalized(s)))
                        .limit(6)
                        .toList();
        if (extra.isEmpty()) {
            return existing;
        }
        String kind = field.role() == SemanticType.MEASURE ? "指标" : "维度";
        for (String alias : extra) {
            String basis =
                    explicit.get(field).contains(alias)
                            ? "列注释"
                            : AliasPolicy.compact(alias) ? "业务名称变体" : "字段分词";
            evidence.add(new DatabasePlanner.ProposedTerm(kind, name, alias, basis));
        }
        var all = new LinkedHashSet<>(existing);
        all.addAll(extra);
        return List.copyOf(all);
    }

    private void bindings(
            DatasetSpec draft,
            PlanTable item,
            Map<String, FieldSpec> byField,
            Map<String, FieldSpec> dims) {
        for (var f : item.spec().fields()) {
            if (terms.containsKey(f)) {
                byField.put(f.key(), f);
            }
        }
        for (var f : draft.fields()) {
            if (!f.alias().equals(draft.base().alias())) {
                String table = draft.tableOf(f.alias()).orElse("");
                var target = references.getOrDefault(table, Map.of()).get(f.column());
                if (target != null
                        && f.dimension() != null
                        && usable(f)
                        && target.name().equals(f.name())
                        && draft.joins().stream().filter(j -> j.table().equals(table)).count()
                                == 1) {
                    dims.put(f.dimension(), target);
                    byField.put(f.key(), target);
                }
                continue;
            }
            var original = byField.get(f.key());
            if (original == null
                    || !usable(f)
                    || !original.column().equals(f.column())
                    || original.role() != f.role()) {
                byField.remove(f.key());
            } else if (f.dimension() != null) {
                dims.put(f.dimension(), original);
            }
        }
    }
}
