package io.staffos.modeling;

import io.staffos.datasource.DataSourceRecord;
import io.staffos.datasource.DataSourceType;
import io.staffos.datasource.TableMeta;
import io.staffos.freshness.FreshnessRule;
import io.staffos.modeling.DatasetSpec.AggSpec;
import io.staffos.modeling.DatasetSpec.DimensionSpec;
import io.staffos.modeling.DatasetSpec.FieldSpec;
import io.staffos.modeling.DatasetSpec.JoinSpec;
import io.staffos.modeling.DatasetSpec.MetricSpec;
import io.staffos.query.compile.CaliberTimeline;
import io.staffos.query.compile.Dialect;
import io.staffos.semantic.model.Aggregation;
import io.staffos.semantic.model.DataSource;
import io.staffos.semantic.model.Dataset;
import io.staffos.semantic.model.Dataset.DatasetField;
import io.staffos.semantic.model.Dimension;
import io.staffos.semantic.model.Enums.CaliberStatus;
import io.staffos.semantic.model.Enums.DatasetType;
import io.staffos.semantic.model.Enums.JoinType;
import io.staffos.semantic.model.Enums.MetricType;
import io.staffos.semantic.model.FieldFilter;
import io.staffos.semantic.model.Metric;
import io.staffos.semantic.model.MetricCaliber;
import io.staffos.semantic.model.PhysicalTable;
import io.staffos.semantic.model.SemanticModel;
import io.staffos.semantic.model.SemanticModel.Owned;
import io.staffos.semantic.model.TableFamily;
import java.time.Clock;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.StringJoiner;
import org.jspecify.annotations.Nullable;

/**
 * Compiles a draft into semantic layer objects and applies it to a model builder. Applying first
 * removes what the previously published version created, so publishing again replaces it cleanly.
 *
 * <p>Metrics that already exist keep their caliber versions: once published, a metric's computation
 * is changed through caliber governance, not here. Only its descriptive attributes (name, synonyms,
 * description, unit, format, polarity) follow the draft.
 */
public final class SpecCompiler {

    private SpecCompiler() {}

    /** 试算、发布检查和影响分析共用相同的候选快照。 */
    static SemanticModel candidate(
            SemanticModel current,
            DatasetSpec draft,
            @Nullable DatasetSpec previous,
            DataSourceType type,
            List<TableMeta> tables,
            String tenant,
            String user,
            Clock clock) {
        return apply(
                        current.toBuilder(),
                        current,
                        draft,
                        previous,
                        type,
                        tables,
                        tenant,
                        user,
                        LocalDate.now(clock))
                .build();
    }

    /**
     * 底表和全部关联表。底表分段时合并各段，日期参数按出现顺序加入 {@code params}，因此须在其他条件之前调用。
     *
     * @param usedIn 使用这些表的其余 SQL，据此确定需要的列
     */
    static String from(Dataset ds, String usedIn, String dialect, List<Object> params) {
        Dialect d = Dialect.of(dialect);
        StringBuilder sb = new StringBuilder(" " + ds.baseAlias());
        List<Object> joinParams = new ArrayList<>();
        List<Dataset.Join> ordered = new ArrayList<>();
        for (Dataset.Join j : ds.joins()) {
            String p = j.parentAlias();
            if (p == null || p.isBlank() || ds.baseAlias().equals(p)) {
                ordered.add(j);
            }
        }
        for (Dataset.Join j : ds.joins()) {
            if (!ordered.contains(j)) {
                ordered.add(j);
            }
        }
        for (Dataset.Join j : ordered) {
            var js = CaliberTimeline.joinSource(ds, j, d);
            sb.append(j.type() == JoinType.LEFT ? " LEFT JOIN " : " JOIN ")
                    .append(js.text())
                    .append(' ')
                    .append(j.alias())
                    .append(" ON ")
                    .append(j.on());
            joinParams.addAll(js.params());
        }
        var base = CaliberTimeline.baseSource(ds, usedIn + sb, d);
        params.addAll(base.params());
        params.addAll(joinParams);
        return base.text() + sb;
    }

    /** 数据集会从底表读取的列：已发布字段、它们引用的字段、关联键和更新时效的分区列。 */
    static List<String> baseColumns(DatasetSpec spec) {
        Set<String> out = new java.util.TreeSet<>();
        String alias = spec.base().alias();
        for (FieldSpec f : spec.fields()) {
            if (omitted(spec, f)) {
                continue;
            }
            List<String> read = new ArrayList<>(List.of(f.key()));
            if (f.calculated()) {
                try {
                    read.addAll(CalcSql.render(spec, f, "h2").refs());
                } catch (CalcExpression.CalcError e) {
                    // 无法转换的计算字段不会发布，由 CalcChecks 说明原因。
                    continue;
                }
            }
            read.stream()
                    .flatMap(k -> spec.field(k).stream())
                    .filter(x -> !x.calculated() && x.alias().equals(alias))
                    .forEach(x -> out.add(x.column()));
        }
        spec.joins().stream()
                .filter(j -> {
                    String p = j.parentAlias();
                    return p == null || p.isBlank() || alias.equals(p);
                })
                .forEach(j -> j.keys().forEach(k -> out.add(k.baseColumn())));
        try {
            FreshnessRule.parse(spec.freshnessSla())
                    .map(FreshnessRule::column)
                    .ifPresent(c -> out.add(c.toLowerCase(java.util.Locale.ROOT)));
        } catch (IllegalArgumentException e) {
            // 格式错误由 SpecValidator 说明。
        }
        return List.copyOf(out);
    }

    /** 隐藏且没有其他用途的字段不发布。 */
    private static boolean omitted(DatasetSpec spec, FieldSpec f) {
        return f.hidden()
                && !f.key().equals(spec.timeField())
                && !usedByMetrics(spec, f.key())
                && !usedByTableFilters(spec, f.key());
    }

    private static boolean usedByTableFilters(DatasetSpec spec, String fieldKey) {
        if (spec.baseFilters().stream().anyMatch(flt -> fieldKey.equals(flt.field()))) {
            return true;
        }
        return spec.joins().stream()
                .flatMap(j -> j.filters().stream())
                .anyMatch(flt -> fieldKey.equals(flt.field()));
    }

    /** The semantic dialect for a data source type. */
    public static String dialect(DataSourceType type) {
        return type.dialectId().storedName();
    }

    /** The semantic dataset a draft publishes as, in H2 SQL (enough for keys and structure). */
    public static Dataset dataset(DatasetSpec spec) {
        return dataset(spec, "h2");
    }

    /**
     * The semantic dataset a draft publishes as; hidden fields are left out. Calculated fields become
     * SQL expressions in the dialect; one that does not translate is left out (the validator reports
     * why).
     */
    public static Dataset dataset(DatasetSpec spec, String dialect) {
        return dataset(spec, dialect, null);
    }

    private static Dataset dataset(
            DatasetSpec spec, String dialect, @Nullable Map<String, List<String>> verified) {
        List<Dataset.Join> joins = new ArrayList<>();
        for (JoinSpec j : spec.joins()) {
            joins.add(
                    new Dataset.Join(
                            j.table(),
                            j.alias(),
                            on(spec, j),
                            j.cardinality(),
                            j.type(),
                            null,
                            toFieldFilters(j.filters()),
                            j.parentAlias()));
        }
        List<DatasetField> fields = new ArrayList<>();
        for (FieldSpec f : spec.fields()) {
            if (omitted(spec, f)) {
                continue;
            }
            String description = SourceDictionary.publishedDescription(spec, f);
            if (!f.calculated()) {
                fields.add(
                        new DatasetField(
                                f.key(),
                                f.alias() + "." + f.column(),
                                f.dataType(),
                                f.role(),
                                f.sensitivity(),
                                f.dimension(),
                                description,
                                List.of(),
                                List.of(),
                                verified == null
                                        ? null
                                        : verified.getOrDefault(f.key(), List.of())));
                continue;
            }
            try {
                CalcSql.Rendered r = CalcSql.render(spec, f, dialect);
                fields.add(
                        new DatasetField(
                                f.key(),
                                r.sql(),
                                CalcSql.dataType(r.type()),
                                f.role(),
                                Math.max(f.sensitivity(), r.sensitivity()),
                                f.dimension(),
                                description,
                                r.uses(),
                                r.directRefs()));
            } catch (CalcExpression.CalcError e) {
                // Left out: SpecValidator blocks publishing with the reason.
            }
        }
        DatasetType dsType =
                spec.base().customSql()
                        ? DatasetType.SQL_VIEW
                        : spec.joins().isEmpty() ? DatasetType.SINGLE_TABLE : DatasetType.STAR;
        return new Dataset(
                spec.key(),
                spec.name(),
                spec.domain(),
                dsType,
                spec.grain(),
                spec.dataSource(),
                spec.base().table(),
                spec.base().alias(),
                joins,
                Objects.requireNonNullElse(spec.timeField(), ""),
                spec.freshnessSla(),
                fields,
                spec.base().sql(),
                spec.segments().isEmpty()
                        ? null
                        : new TableFamily(spec.segments(), baseColumns(spec)),
                toFieldFilters(spec.baseFilters()));
    }

    private static List<FieldFilter> toFieldFilters(List<DatasetSpec.FilterSpec> filters) {
        return filters.stream()
                .map(flt ->
                        new FieldFilter(flt.field(), flt.op(), List.<Object>copyOf(flt.values())))
                .toList();
    }

    /** The join condition, e.g. {@code f.region_code = r.region_code} or 2-level {@code r.area_code = a.area_code}. */
    public static String on(DatasetSpec spec, JoinSpec j) {
        String parentAlias = j.parentAlias();
        String leftAlias =
                parentAlias == null || parentAlias.isBlank() ? spec.base().alias() : parentAlias;
        StringJoiner on = new StringJoiner(" AND ");
        for (var k : j.keys()) {
            on.add(leftAlias + "." + k.baseColumn() + " = " + j.alias() + "." + k.lookupColumn());
        }
        return on.toString();
    }

    /**
     * Applies a draft to a builder.
     *
     * @param b builder seeded with the current model
     * @param spec the draft to publish
     * @param previous the version published before, whose dimensions and metrics are replaced
     * @param type the data source's type
     * @param tables synced tables of the data source, for physical table metadata
     * @param tenant whom the dataset, its dimensions and metrics belong to; {@code *} for everyone
     * @param owner recorded as metric owner and caliber approver
     * @param today first effective day of new calibers
     */
    public static SemanticModel.Builder apply(
            SemanticModel.Builder b,
            SemanticModel current,
            DatasetSpec spec,
            @Nullable DatasetSpec previous,
            DataSourceType type,
            List<TableMeta> tables,
            String tenant,
            String owner,
            LocalDate today) {
        return apply(
                b, current, spec, previous, new Catalog(type, tables, null), tenant, owner, today);
    }

    /** 发布与重载都要把可用于计价的数量列写入语义快照。 */
    static SemanticModel.Builder publish(
            SemanticModel.Builder b,
            SemanticModel current,
            DatasetSpec spec,
            @Nullable DatasetSpec previous,
            DataSourceRecord source,
            List<TableMeta> tables,
            String tenant,
            String owner,
            LocalDate today) {
        var verified =
                spec.metrics().stream().anyMatch(PriceBasis::isRate)
                        ? QuantityProof.verifiedUnits(source, spec, tables)
                        : null;
        return apply(
                b,
                current,
                spec,
                previous,
                new Catalog(source.type(), tables, verified),
                tenant,
                owner,
                today);
    }

    private record Catalog(
            DataSourceType type,
            List<TableMeta> tables,
            @Nullable Map<String, List<String>> verified) {}

    private static SemanticModel.Builder apply(
            SemanticModel.Builder b,
            SemanticModel current,
            DatasetSpec spec,
            @Nullable DatasetSpec previous,
            Catalog catalog,
            String tenant,
            String owner,
            LocalDate today) {
        var type = catalog.type();
        var tables = catalog.tables();
        if (previous != null) {
            remove(b, current, previous, spec);
        }
        if (!b.hasDataSource(spec.dataSource())) {
            b.putDataSource(new DataSource(spec.dataSource(), dialect(type), ""))
                    .own(Owned.DATA_SOURCE, spec.dataSource(), tenant);
        }
        for (DimensionSpec d : spec.dimensions()) {
            b.putDimension(
                    new Dimension(
                            d.key(),
                            d.name(),
                            d.synonyms(),
                            spec.domain(),
                            d.type(),
                            d.parent(),
                            d.values().stream()
                                    .map(v ->
                                            new Dimension.DimensionValue(
                                                    v.value(), v.aliases(), v.label()))
                                    .toList()));
        }
        b.putDataset(dataset(spec, dialect(type), catalog.verified()));
        for (MetricSpec m : spec.metrics()) {
            putMetric(b, current, spec, m, owner, today);
        }
        putTables(b, spec, tables, tenant);
        own(b, current, spec, previous, tenant);
        return b;
    }

    /** Records the tenant; a key the deployed catalog already defines stays shared. */
    private static void own(
            SemanticModel.Builder b,
            SemanticModel current,
            DatasetSpec spec,
            @Nullable DatasetSpec previous,
            String tenant) {
        if (previous != null || !shared(current, Owned.DATASET, spec.key())) {
            b.own(Owned.DATASET, spec.key(), tenant);
        }
        for (DimensionSpec d : spec.dimensions()) {
            if (previous != null && previous.dimension(d.key()).isPresent()
                    || !shared(current, Owned.DIMENSION, d.key())) {
                b.own(Owned.DIMENSION, d.key(), tenant);
            }
        }
        for (MetricSpec m : spec.metrics()) {
            if (previous != null && previous.metric(m.key()).isPresent()
                    || !shared(current, Owned.METRIC, m.key())) {
                b.own(Owned.METRIC, m.key(), tenant);
            }
        }
    }

    private static boolean shared(SemanticModel model, Owned kind, String key) {
        return model.has(kind, key) && model.owner(kind, key).isEmpty();
    }

    /** Removes everything a published version created, keeping what {@code next} still defines. */
    static void remove(
            SemanticModel.Builder b,
            SemanticModel current,
            DatasetSpec previous,
            @Nullable DatasetSpec next) {
        b.removeDataset(previous.key());
        for (DimensionSpec d : previous.dimensions()) {
            if (next == null || next.dimension(d.key()).isEmpty()) {
                b.removeDimension(d.key());
            }
        }
        for (MetricSpec m : previous.metrics()) {
            if (next == null || next.metric(m.key()).isEmpty()) {
                b.removeMetric(m.key());
            }
        }
        for (String alias : previous.aliases()) {
            if (alias.equals(previous.base().alias()) && previous.base().customSql()) {
                continue;
            }
            for (String table : tables(previous, alias)) {
                current.table(previous.dataSource(), table)
                        .filter(t -> MODELED.equals(t.description()))
                        .ifPresent(t -> b.removeTable(t.dataSource(), t.name()));
            }
        }
    }

    /** 一个别名对应的物理表；底表分段时有多张。 */
    private static List<String> tables(DatasetSpec spec, String alias) {
        return alias.equals(spec.base().alias())
                ? spec.baseTables()
                : List.of(spec.tableOf(alias).orElseThrow());
    }

    /** Marks physical tables registered by modeling, so YAML-defined ones are never touched. */
    static final String MODELED = "由数据集建模登记";

    private static void putMetric(
            SemanticModel.Builder b,
            SemanticModel current,
            DatasetSpec spec,
            MetricSpec m,
            String owner,
            LocalDate today) {
        var existing = current.metric(m.key());
        String caliberId = m.key() + "@v1";
        if (existing.isPresent() && existing.get().defaultCaliber() != null) {
            caliberId = Objects.requireNonNull(existing.get().defaultCaliber());
        } else {
            b.putCaliber(
                    new MetricCaliber(
                            caliberId,
                            m.key(),
                            1,
                            spec.key(),
                            agg(m.aggregation()),
                            agg(m.numerator()),
                            agg(m.denominator()),
                            m.filters().stream()
                                    .map(f ->
                                            new FieldFilter(
                                                    f.field(),
                                                    f.op(),
                                                    List.<Object>copyOf(f.values())))
                                    .toList(),
                            Objects.requireNonNullElse(spec.timeField(), ""),
                            m.additivity(),
                            "数据集 " + spec.name(),
                            today,
                            null,
                            CaliberStatus.ACTIVE,
                            owner,
                            null,
                            null,
                            null,
                            null));
        }
        b.putMetric(
                new Metric(
                        m.key(),
                        m.name(),
                        m.synonyms(),
                        m.description(),
                        spec.domain(),
                        MetricType.ATOMIC,
                        m.unit(),
                        m.format(),
                        m.polarity(),
                        caliberId,
                        existing.map(Metric::owner).orElse(owner),
                        List.of(),
                        existing.map(Metric::offline).orElse(null)));
    }

    private static @Nullable Aggregation agg(@Nullable AggSpec a) {
        return a == null ? null : new Aggregation(a.function(), a.field());
    }

    /** Registers column sensitivity for the tables used, unless the YAML model defines them. */
    private static void putTables(
            SemanticModel.Builder b, DatasetSpec spec, List<TableMeta> tables, String tenant) {
        for (String alias : spec.aliases()) {
            if (alias.equals(spec.base().alias()) && spec.base().customSql()) {
                continue;
            }
            for (String table : tables(spec, alias)) {
                putTable(b, spec, alias, table, tables, tenant);
            }
        }
    }

    private static void putTable(
            SemanticModel.Builder b,
            DatasetSpec spec,
            String alias,
            String table,
            List<TableMeta> tables,
            String tenant) {
        TableMeta meta =
                tables.stream()
                        .filter(t -> t.name().equalsIgnoreCase(table))
                        .findFirst()
                        .orElse(null);
        if (meta == null || b.hasTable(spec.dataSource(), table)) {
            return;
        }
        Map<String, Integer> sensitivity = new HashMap<>();
        for (FieldSpec f : spec.fields()) {
            if (!f.calculated() && f.alias().equals(alias)) {
                sensitivity.merge(f.column(), f.sensitivity(), Math::max);
            }
        }
        List<PhysicalTable.Column> cols = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (TableMeta.Column c : meta.columns()) {
            String name = c.name().toLowerCase(java.util.Locale.ROOT);
            if (seen.add(name)) {
                cols.add(
                        new PhysicalTable.Column(
                                name,
                                c.dataType(),
                                // 没有建成可见字段的原始列，也不能经物理目录意外变成公开列。
                                sensitivity.computeIfAbsent(name, ignored -> omittedLevel(c)),
                                Objects.toString(c.remarks(), "")));
            }
        }
        b.putTable(new PhysicalTable(spec.dataSource(), meta.name(), MODELED, cols, Map.of()))
                .own(Owned.TABLE, spec.dataSource() + "." + meta.name(), tenant);
    }

    private static int omittedLevel(TableMeta.Column column) {
        int level =
                Math.max(
                        FieldInference.fileSensitivity(column.name()),
                        FieldInference.fileSensitivity(Objects.toString(column.remarks(), "")));
        return level >= 2 ? level : 0;
    }

    /** Whether a metric of the spec aggregates or filters on the field. */
    static boolean usedByMetrics(DatasetSpec spec, String field) {
        for (MetricSpec m : spec.metrics()) {
            for (AggSpec a :
                    java.util.Arrays.asList(m.aggregation(), m.numerator(), m.denominator())) {
                if (a != null && a.field().equals(field)) {
                    return true;
                }
            }
            if (m.filters().stream().anyMatch(f -> f.field().equals(field))) {
                return true;
            }
        }
        return false;
    }
}
