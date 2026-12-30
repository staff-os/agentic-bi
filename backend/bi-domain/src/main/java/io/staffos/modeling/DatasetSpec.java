package io.staffos.modeling;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.staffos.semantic.model.Enums.Additivity;
import io.staffos.semantic.model.Enums.AggFunction;
import io.staffos.semantic.model.Enums.Cardinality;
import io.staffos.semantic.model.Enums.DimensionType;
import io.staffos.semantic.model.Enums.JoinType;
import io.staffos.semantic.model.Enums.Polarity;
import io.staffos.semantic.model.Enums.SemanticType;
import io.staffos.semantic.model.TableFamily;
import io.staffos.semantic.model.TimePartitionBinding;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.UnaryOperator;
import org.jspecify.annotations.Nullable;

/**
 * A dataset as the modeling screens edit it: a base table, many-to-one lookup tables, fields, the
 * dimensions it introduces and the metrics defined on it. Publishing compiles it into the semantic
 * layer ({@link SpecCompiler}).
 *
 * @param key stable key, also the semantic dataset key
 * @param name display name
 * @param description what the dataset is for
 * @param domain business domain key
 * @param dataSource data source key
 * @param grain what one base row means, e.g. "省份 × 渠道 × 日"
 * @param freshnessSla when data is expected to be ready, e.g. "T+1 06:00"
 * @param base the base (fact) table
 * @param joins lookup tables joined to the base table
 * @param timeField key of the main time field
 * @param fields fields, including hidden ones
 * @param dimensions dimensions this dataset creates (shared ones are only referenced by fields)
 * @param metrics metrics computed on this dataset
 * @param segments 底表按业务日期切换时每张表的起止日期，主表须是其中一段；为空表示始终读取主表
 */
public record DatasetSpec(
        String key,
        String name,
        String description,
        String domain,
        String dataSource,
        String grain,
        String freshnessSla,
        TableRef base,
        List<JoinSpec> joins,
        @Nullable String timeField,
        List<FieldSpec> fields,
        List<DimensionSpec> dimensions,
        List<MetricSpec> metrics,
        List<TimePartitionBinding> segments,
        @JsonInclude(JsonInclude.Include.NON_EMPTY) List<FilterSpec> baseFilters) {

    @SuppressWarnings("checkstyle:ParameterNumber")
    public DatasetSpec(
            String key,
            String name,
            String description,
            String domain,
            String dataSource,
            String grain,
            String freshnessSla,
            TableRef base,
            List<JoinSpec> joins,
            @Nullable String timeField,
            List<FieldSpec> fields,
            List<DimensionSpec> dimensions,
            List<MetricSpec> metrics,
            List<TimePartitionBinding> segments) {
        this(
                key,
                name,
                description,
                domain,
                dataSource,
                grain,
                freshnessSla,
                base,
                joins,
                timeField,
                fields,
                dimensions,
                metrics,
                segments,
                List.of());
    }

    public @Nullable GrainEvidence grainEvidence() {
        return base.grainEvidence();
    }

    DatasetSpec withGrainEvidence(@Nullable GrainEvidence proof) {
        return new DatasetSpec(
                key,
                name,
                description,
                domain,
                dataSource,
                grain,
                freshnessSla,
                new TableRef(base.table(), base.alias(), base.sql(), proof),
                joins,
                timeField,
                fields,
                dimensions,
                metrics,
                segments);
    }

    public DatasetSpec {
        description = description == null ? "" : description;
        grain = grain == null ? "" : grain;
        freshnessSla = freshnessSla == null ? "" : freshnessSla;
        joins = joins == null ? List.of() : List.copyOf(joins);
        fields = fields == null ? List.of() : List.copyOf(fields);
        dimensions = dimensions == null ? List.of() : List.copyOf(dimensions);
        metrics = metrics == null ? List.of() : List.copyOf(metrics);
        segments = segments == null ? List.of() : List.copyOf(segments);
        baseFilters = baseFilters == null ? List.of() : List.copyOf(baseFilters);
    }

    /** 主表和各段使用的物理表，去掉重复。自定义 SQL 返回空。 */
    public List<String> baseTables() {
        if (base.customSql()) {
            return List.of();
        }
        List<String> out = new ArrayList<>();
        out.add(base.table());
        for (String t : new TableFamily(segments, List.of()).tables()) {
            if (out.stream().noneMatch(t::equalsIgnoreCase)) {
                out.add(t);
            }
        }
        return out;
    }

    /** All aliases in use: the base table's and each join's. */
    public List<String> aliases() {
        List<String> out = new ArrayList<>();
        out.add(base.alias());
        joins.forEach(j -> out.add(j.alias()));
        return out;
    }

    /** The physical table behind an alias. */
    public Optional<String> tableOf(String alias) {
        if (base.alias().equals(alias)) {
            return Optional.of(base.table());
        }
        return joins.stream().filter(j -> j.alias().equals(alias)).map(JoinSpec::table).findFirst();
    }

    public Optional<FieldSpec> field(String fieldKey) {
        return fields.stream().filter(f -> f.key().equals(fieldKey)).findFirst();
    }

    public Optional<MetricSpec> metric(String metricKey) {
        return metrics.stream().filter(m -> m.key().equals(metricKey)).findFirst();
    }

    public Optional<DimensionSpec> dimension(String dimensionKey) {
        return dimensions.stream().filter(d -> d.key().equals(dimensionKey)).findFirst();
    }

    /** A copy with other fields. */
    /** A copy with this field replacing the one with its key, or added at the end. */
    public DatasetSpec withField(FieldSpec next) {
        List<FieldSpec> list = new java.util.ArrayList<>();
        boolean replaced = false;
        for (FieldSpec f : fields) {
            if (f.key().equals(next.key())) {
                list.add(next);
                replaced = true;
            } else {
                list.add(f);
            }
        }
        if (!replaced) {
            list.add(next);
        }
        return withFields(list);
    }

    public DatasetSpec withFields(List<FieldSpec> next) {
        return new DatasetSpec(
                key,
                name,
                description,
                domain,
                dataSource,
                grain,
                freshnessSla,
                base,
                joins,
                timeField,
                next,
                dimensions,
                metrics,
                segments,
                baseFilters);
    }

    /** A copy with other joins, fields and dimensions (adding or removing a lookup table). */
    public DatasetSpec withModel(
            List<JoinSpec> nextJoins,
            List<FieldSpec> nextFields,
            List<DimensionSpec> nextDimensions) {
        return new DatasetSpec(
                key,
                name,
                description,
                domain,
                dataSource,
                grain,
                freshnessSla,
                base,
                nextJoins,
                timeField,
                nextFields,
                nextDimensions,
                metrics,
                segments,
                baseFilters);
    }

    /** A copy with other dimensions. */
    public DatasetSpec withDimensions(List<DimensionSpec> next) {
        return new DatasetSpec(
                key,
                name,
                description,
                domain,
                dataSource,
                grain,
                freshnessSla,
                base,
                joins,
                timeField,
                fields,
                next,
                metrics,
                segments,
                baseFilters);
    }

    /** A copy with other metrics. */
    public DatasetSpec withMetrics(List<MetricSpec> next) {
        return new DatasetSpec(
                key,
                name,
                description,
                domain,
                dataSource,
                grain,
                freshnessSla,
                base,
                joins,
                timeField,
                fields,
                dimensions,
                next,
                segments,
                baseFilters);
    }

    /** A copy with one dimension replaced (or added). */
    public DatasetSpec mapDimension(String dimensionKey, UnaryOperator<DimensionSpec> change) {
        List<DimensionSpec> next = new ArrayList<>();
        for (DimensionSpec d : dimensions) {
            next.add(d.key().equals(dimensionKey) ? change.apply(d) : d);
        }
        return withDimensions(next);
    }

    /**
     * A table (or custom SQL subquery) and the alias it has in generated SQL.
     *
     * @param table table name as synced from the data source (empty for custom SQL datasets)
     * @param alias lower-case alias, unique in the dataset
     * @param grainEvidence 已采用的行身份依据，旧草稿和未核实的粒度为空
     * @param sql read-only SQL query when the base is custom SQL, otherwise null
     */
    public record TableRef(
            String table,
            String alias,
            @Nullable String sql,
            @JsonInclude(JsonInclude.Include.NON_NULL) @Nullable GrainEvidence grainEvidence) {
        public TableRef(String table, String alias, @Nullable String sql) {
            this(table, alias, sql, null);
        }

        /** 粒度证据不属于不可变的物理主表定位信息。 */
        boolean sameSource(TableRef other) {
            return table.equals(other.table())
                    && alias.equals(other.alias())
                    && java.util.Objects.equals(sql, other.sql());
        }

        public TableRef {
            table = table == null ? "" : table;
            sql = sql == null || sql.isBlank() ? null : sql.strip();
        }

        /** Reference to a physical table (no custom SQL). */
        public TableRef(String table, String alias) {
            this(table, alias, null);
        }

        /** Whether this base is backed by a custom SQL query rather than a physical table. */
        public boolean customSql() {
            return sql != null && !sql.isBlank();
        }
    }

    /**
     * A lookup table joined to the base table.
     *
     * @param table table name
     * @param alias alias
     * @param type left (keeps unmatched base rows) or inner
     * @param cardinality many-to-one or one-to-one; one-to-many is rejected
     * @param keys column pairs, base table column first
     */
    public record JoinSpec(
            String table,
            String alias,
            JoinType type,
            Cardinality cardinality,
            List<KeyPair> keys,
            @Nullable String evidence,
            @JsonInclude(JsonInclude.Include.NON_EMPTY) List<FilterSpec> filters,
            @JsonInclude(JsonInclude.Include.NON_NULL) @Nullable String parentAlias) {
        public JoinSpec(
                String table,
                String alias,
                JoinType type,
                Cardinality cardinality,
                List<KeyPair> keys,
                @Nullable String evidence,
                List<FilterSpec> filters) {
            this(table, alias, type, cardinality, keys, evidence, filters, null);
        }

        public JoinSpec(
                String table,
                String alias,
                JoinType type,
                Cardinality cardinality,
                List<KeyPair> keys,
                @Nullable String evidence) {
            this(table, alias, type, cardinality, keys, evidence, List.of(), null);
        }

        public JoinSpec(
                String table,
                String alias,
                JoinType type,
                Cardinality cardinality,
                List<KeyPair> keys) {
            this(table, alias, type, cardinality, keys, null, List.of(), null);
        }

        public JoinSpec {
            type = type == null ? JoinType.LEFT : type;
            cardinality = cardinality == null ? Cardinality.MANY_TO_ONE : cardinality;
            keys = keys == null ? List.of() : List.copyOf(keys);
            filters = filters == null ? List.of() : List.copyOf(filters);
            parentAlias = parentAlias == null || parentAlias.isBlank() ? null : parentAlias.strip();
        }
    }

    /**
     * One equality of a join condition.
     *
     * @param baseColumn column of the base table
     * @param lookupColumn column of the lookup table
     */
    public record KeyPair(String baseColumn, String lookupColumn) {}

    /**
     * A field: one column of the base or a lookup table.
     *
     * @param key stable key, unique in the dataset
     * @param alias alias of the table the column is on
     * @param column column name as synced
     * @param dataType the database type name
     * @param role measure, dimension, time or identifier
     * @param name display name
     * @param description meaning
     * @param sensitivity 0 public .. 3 secret
     * @param hidden left out of the published dataset
     * @param dimension bound semantic dimension key (dimension and time fields)
     * @param suspectedSensitive the column name looks like personal data; shown until confirmed
     */
    public record FieldSpec(
            String key,
            String alias,
            String column,
            String dataType,
            SemanticType role,
            String name,
            String description,
            int sensitivity,
            boolean hidden,
            @Nullable String dimension,
            boolean suspectedSensitive,
            @Nullable Calc calc) {
        public FieldSpec {
            description = description == null ? "" : description;
            name = name == null || name.isBlank() ? key : name;
            column = column == null ? "" : column;
        }

        /** Whether the field is computed (an expression or a grouping) rather than a column. */
        public boolean calculated() {
            return calc != null;
        }

        /** 取消隐藏的副本。直接读取某个字段时使用，使它读取的列计入数据集用到的列。 */
        FieldSpec shown() {
            return hidden
                    ? new FieldSpec(
                            key,
                            alias,
                            column,
                            dataType,
                            role,
                            name,
                            description,
                            sensitivity,
                            false,
                            dimension,
                            suspectedSensitive,
                            calc)
                    : this;
        }
    }

    /**
     * How a calculated field is computed.
     *
     * @param kind {@code expression} or {@code group}
     * @param expression the expression, for {@code expression}
     * @param source the grouped field, for {@code group}
     * @param mode {@code values} or {@code ranges}, for {@code group}
     * @param groups the groups: a name and its values (values mode), or one name per range
     * @param breaks ascending range boundaries (ranges mode)
     * @param other name for values in no group; {@code null} keeps the value itself (values mode)
     */
    public record Calc(
            String kind,
            @Nullable String expression,
            @Nullable String source,
            @Nullable String mode,
            List<Group> groups,
            List<Double> breaks,
            @Nullable String other) {
        public static final String EXPRESSION = "expression";
        public static final String GROUP = "group";

        public Calc {
            kind = kind == null ? EXPRESSION : kind;
            groups = groups == null ? List.of() : List.copyOf(groups);
            breaks = breaks == null ? List.of() : List.copyOf(breaks);
        }

        public static Calc expression(String expression) {
            return new Calc(EXPRESSION, expression, null, null, List.of(), List.of(), null);
        }

        public boolean group() {
            return GROUP.equals(kind);
        }
    }

    /** A named group of values. */
    public record Group(String name, List<String> values) {
        public Group {
            name = name == null ? "" : name;
            values = values == null ? List.of() : List.copyOf(values);
        }
    }

    /**
     * A dimension the dataset creates.
     *
     * @param key global dimension key
     * @param name display name
     * @param synonyms other names users say
     * @param type normal, time or geo
     * @param parent the coarser dimension it rolls up to
     * @param values known values and aliases, used to recognize values in questions
     */
    public record DimensionSpec(
            String key,
            String name,
            List<String> synonyms,
            DimensionType type,
            @Nullable String parent,
            List<ValueSpec> values) {
        public DimensionSpec {
            synonyms = synonyms == null ? List.of() : List.copyOf(synonyms);
            type = type == null ? DimensionType.NORMAL : type;
            values = values == null ? List.of() : List.copyOf(values);
        }

        /** A copy with other values. */
        public DimensionSpec withValues(List<ValueSpec> next) {
            return new DimensionSpec(key, name, synonyms, type, parent, next);
        }
    }

    /**
     * A dimension value and its aliases.
     *
     * @param value canonical value as stored in the data
     * @param aliases other spellings users write
     * @param label what a stored code stands for, shown instead of the code; null when the value
     *     already reads well
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record ValueSpec(String value, List<String> aliases, @Nullable String label) {
        public ValueSpec {
            aliases = aliases == null ? List.of() : List.copyOf(aliases);
            label = label == null || label.isBlank() ? null : label.strip();
        }

        public ValueSpec(String value, List<String> aliases) {
            this(value, aliases, null);
        }
    }

    /**
     * A metric defined on the dataset. Exactly one of {@code aggregation} or {@code numerator}+{@code
     * denominator} is set.
     *
     * @param key global metric key
     * @param name display name
     * @param synonyms other names users say
     * @param description definition in plain words
     * @param aggregation aggregate of one field
     * @param numerator numerator of a ratio
     * @param denominator denominator of a ratio
     * @param filters conditions that are part of the definition
     * @param additivity roll-up rule
     * @param unit unit, e.g. 元 or %
     * @param format number, percent or currency
     * @param polarity which direction is good
     * @param fileEvidence 文件建议所依据的来源版本和字段摘要，旧草稿与手工指标可为空
     */
    public record MetricSpec(
            String key,
            String name,
            List<String> synonyms,
            String description,
            @Nullable AggSpec aggregation,
            @Nullable AggSpec numerator,
            @Nullable AggSpec denominator,
            List<FilterSpec> filters,
            Additivity additivity,
            String unit,
            String format,
            Polarity polarity,
            @Nullable String fileEvidence) {
        public MetricSpec {
            synonyms = synonyms == null ? List.of() : List.copyOf(synonyms);
            description = description == null ? "" : description;
            filters = filters == null ? List.of() : List.copyOf(filters);
            unit = unit == null ? "" : unit;
            format = format == null || format.isBlank() ? "number" : format;
            polarity = polarity == null ? Polarity.HIGHER_BETTER : polarity;
        }

        /** True for numerator / denominator metrics. */
        public boolean ratio() {
            return numerator != null || denominator != null;
        }

        /** How the metric is computed, for comparing a draft with what is published. */
        public String computation() {
            return aggregation
                    + "|"
                    + numerator
                    + "|"
                    + denominator
                    + "|"
                    + filters
                    + "|"
                    + additivity;
        }
    }

    /**
     * An aggregate of one field.
     *
     * @param function aggregate function
     * @param field field key
     */
    public record AggSpec(AggFunction function, String field) {}

    /**
     * A condition on a field.
     *
     * @param field field key
     * @param op eq, ne, in, not_in, gt, gte, lt, lte, between, like or is_null
     * @param values operands
     */
    public record FilterSpec(String field, String op, List<String> values) {
        public FilterSpec {
            values = values == null ? List.of() : List.copyOf(values);
        }
    }
}
