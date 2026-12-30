package io.staffos.semantic.model;

import io.staffos.semantic.model.Enums.Cardinality;
import io.staffos.semantic.model.Enums.DatasetType;
import io.staffos.semantic.model.Enums.JoinType;
import io.staffos.semantic.model.Enums.SemanticType;
import java.util.List;
import java.util.Optional;
import org.jspecify.annotations.Nullable;

/**
 * A queryable logical dataset over physical tables.
 *
 * <p>The grain says what one row of the base table means. Joins must be many-to-one or one-to-one:
 * a one-to-many relation would repeat base rows (fan-out), so it is modeled as a separate dataset
 * and combined by drill-across in the compiler.
 *
 * @param key stable key
 * @param name display name
 * @param domain owning domain key
 * @param type single table, star, wide or SQL view
 * @param grain what one base row represents, e.g. "region x channel x day"
 * @param dataSource data source key
 * @param baseTable physical base table (empty for SQL view datasets)
 * @param baseAlias alias of the base table in generated SQL
 * @param joins joined lookup tables
 * @param timeField key of the main time field
 * @param freshnessSla how fresh the data is expected to be
 * @param fields fields exposed by the dataset
 * @param baseSql read-only SQL query when {@code type == SQL_VIEW}, otherwise null
 * @param family 底表按业务日期切换时的各段绑定，未配置时为空
 */
public record Dataset(
        String key,
        String name,
        String domain,
        DatasetType type,
        String grain,
        String dataSource,
        String baseTable,
        String baseAlias,
        List<Join> joins,
        String timeField,
        String freshnessSla,
        List<DatasetField> fields,
        @Nullable String baseSql,
        @Nullable TableFamily family,
        @com.fasterxml.jackson.annotation.JsonInclude(
                        com.fasterxml.jackson.annotation.JsonInclude.Include.NON_EMPTY)
                List<FieldFilter> baseFilters) {

    @SuppressWarnings("checkstyle:ParameterNumber")
    public Dataset(
            String key,
            String name,
            String domain,
            DatasetType type,
            String grain,
            String dataSource,
            String baseTable,
            String baseAlias,
            List<Join> joins,
            String timeField,
            String freshnessSla,
            List<DatasetField> fields,
            @Nullable String baseSql,
            @Nullable TableFamily family) {
        this(
                key,
                name,
                domain,
                type,
                grain,
                dataSource,
                baseTable,
                baseAlias,
                joins,
                timeField,
                freshnessSla,
                fields,
                baseSql,
                family,
                List.of());
    }

    public Dataset {
        baseTable = baseTable == null ? "" : baseTable;
        joins = io.staffos.common.Copies.list(joins);
        fields = io.staffos.common.Copies.list(fields);
        baseFilters = io.staffos.common.Copies.list(baseFilters);
    }

    /** 临时文件使用独立的连接标识，不能由企业数据源表单注册。 */
    public boolean questionFile() {
        return dataSource.equals("upload:" + key) && questionFileKey(key);
    }

    public static boolean questionFileKey(String key) {
        return key.length() == 41 && key.matches("chatfile_[a-f0-9]{32}");
    }

    /** Whether this dataset's base is a custom SQL subquery rather than a physical table. */
    public boolean customSql() {
        return baseSql != null && !baseSql.isBlank();
    }

    /**
     * The SQL FROM target for the base relation: {@code (baseSql)} or {@code baseTable}.
     * 底表分段时没有唯一的取数来源，须由编译器按时间范围选择。
     */
    public String fromSource() {
        if (family != null) {
            throw new IllegalStateException("数据集 " + key + " 的底表按日期分段，不能直接读取主表");
        }
        return customSql() ? "(" + baseSql + ")" : baseTable;
    }

    /** 底表涉及的全部物理表。自定义 SQL 没有可登记的底表，返回空。 */
    public List<String> baseTables() {
        if (customSql()) {
            return List.of();
        }
        return family == null ? List.of(baseTable) : family.tables();
    }

    /** 底表中是否包含这张物理表，不区分大小写。 */
    public boolean readsBase(String table) {
        return baseTables().stream().anyMatch(t -> t.equalsIgnoreCase(table));
    }

    /** Human-readable label for the base source in lineage and summaries. */
    public String baseLabel() {
        return customSql() ? "自定义 SQL" : String.join("、", baseTables());
    }

    public Optional<DatasetField> field(String fieldKey) {
        return fields.stream().filter(f -> f.key().equals(fieldKey)).findFirst();
    }

    /** The same dataset with other fields. */
    Dataset withFields(List<DatasetField> next) {
        return new Dataset(
                key,
                name,
                domain,
                type,
                grain,
                dataSource,
                baseTable,
                baseAlias,
                joins,
                timeField,
                freshnessSla,
                next,
                baseSql,
                family,
                baseFilters);
    }

    /** The field bound to a dimension in this dataset. */
    public Optional<DatasetField> fieldForDimension(String dimensionKey) {
        return fields.stream().filter(f -> dimensionKey.equals(f.dimension())).findFirst();
    }

    /** 只用于单次已授权的业务关系查询。不从用户协议或持久化快照接收。 */
    public record BoundRelation(
            String id,
            long revision,
            String sourceBinding,
            String targetDataset,
            String targetBinding,
            @Nullable Window window) {}

    /** 发生时间列和观察时点只能选一种，起止列由语义绑定解析，观察时点必须作为参数传入。 */
    public record Window(
            @Nullable String factColumn,
            String startColumn,
            String endColumn,
            java.time.@Nullable LocalDateTime observation,
            boolean day) {
        public Window {
            if ((factColumn == null) == (observation == null)) {
                throw new IllegalArgumentException("请指定唯一的业务时间");
            }
            for (String c :
                    List.of(
                            startColumn,
                            endColumn,
                            factColumn == null ? startColumn : factColumn)) {
                if (!c.matches("[A-Za-z_][A-Za-z0-9_]*")) {
                    throw new IllegalArgumentException("历史字段绑定无效");
                }
            }
        }
    }

    /**
     * A join from the base table to a lookup table.
     *
     * @param table physical table
     * @param alias alias used in field expressions
     * @param on join condition between aliased columns, e.g. {@code f.region_code = r.region_code}
     * @param cardinality cardinality from the base table's side
     * @param type inner or left; missing means inner, the behaviour of models written before left
     *     joins existed
     */
    public record Join(
            String table,
            String alias,
            String on,
            Cardinality cardinality,
            JoinType type,
            @com.fasterxml.jackson.annotation.JsonIgnore @Nullable BoundRelation binding,
            @com.fasterxml.jackson.annotation.JsonInclude(
                            com.fasterxml.jackson.annotation.JsonInclude.Include.NON_EMPTY)
                    List<FieldFilter> filters,
            @com.fasterxml.jackson.annotation.JsonInclude(
                            com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
                    @Nullable String parentAlias) {
        public Join(
                String table,
                String alias,
                String on,
                Cardinality cardinality,
                JoinType type,
                @Nullable BoundRelation binding,
                List<FieldFilter> filters) {
            this(table, alias, on, cardinality, type, binding, filters, null);
        }

        public Join(
                String table,
                String alias,
                String on,
                Cardinality cardinality,
                JoinType type,
                @Nullable BoundRelation binding) {
            this(table, alias, on, cardinality, type, binding, List.of(), null);
        }

        public Join(String table, String alias, String on, Cardinality cardinality, JoinType type) {
            this(table, alias, on, cardinality, type, null, List.of(), null);
        }

        public Join {
            type = type == null ? JoinType.INNER : type;
            filters = io.staffos.common.Copies.list(filters);
            parentAlias = parentAlias == null || parentAlias.isBlank() ? null : parentAlias.strip();
        }

        /** An inner join. */
        public Join(String table, String alias, String on, Cardinality cardinality) {
            this(table, alias, on, cardinality, JoinType.INNER);
        }
    }

    /**
     * A dataset field.
     *
     * @param key stable key, unique in the dataset
     * @param expr column reference {@code alias.column}
     * @param dataType SQL type name
     * @param semanticType measure, dimension, time or identifier
     * @param sensitivity 0 public, 1 internal, 2 sensitive, 3 secret
     * @param dimension bound dimension key
     * @param description what the field means
     * @param inputs 计算字段直接引用的字段键
     * @param uses table aliases the expression reads; for a plain column, its own alias
     * @param pricingUnits 建模发布时对该数量列核实的单位，空列表禁止计价，旧模型未登记时为空值
     */
    public record DatasetField(
            String key,
            String expr,
            String dataType,
            SemanticType semanticType,
            int sensitivity,
            @Nullable String dimension,
            String description,
            List<String> uses,
            List<String> inputs,
            @com.fasterxml.jackson.annotation.JsonInclude(
                            com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
                    @Nullable List<String> pricingUnits) {
        public DatasetField(
                String key,
                String expr,
                String dataType,
                SemanticType semanticType,
                int sensitivity,
                @Nullable String dimension,
                String description,
                List<String> uses,
                List<String> inputs) {
            this(
                    key,
                    expr,
                    dataType,
                    semanticType,
                    sensitivity,
                    dimension,
                    description,
                    uses,
                    inputs,
                    null);
        }

        public DatasetField(
                String key,
                String expr,
                String dataType,
                SemanticType semanticType,
                int sensitivity,
                @Nullable String dimension,
                String description,
                List<String> uses) {
            this(
                    key,
                    expr,
                    dataType,
                    semanticType,
                    sensitivity,
                    dimension,
                    description,
                    uses,
                    List.of());
        }

        private static final java.util.regex.Pattern COLUMN =
                java.util.regex.Pattern.compile("[A-Za-z_][A-Za-z0-9_]*\\.[A-Za-z_][A-Za-z0-9_]*");

        public DatasetField {
            inputs = inputs == null ? List.of() : List.copyOf(inputs);
            uses = uses == null || uses.isEmpty() ? prefix(expr) : List.copyOf(uses);
            pricingUnits = pricingUnits == null ? null : List.copyOf(pricingUnits);
        }

        public DatasetField(
                String key,
                String expr,
                String dataType,
                SemanticType semanticType,
                int sensitivity,
                @Nullable String dimension,
                String description) {
            this(key, expr, dataType, semanticType, sensitivity, dimension, description, List.of());
        }

        /** The same field without its dimension. */
        DatasetField unbound() {
            return new DatasetField(
                    key,
                    expr,
                    dataType,
                    semanticType,
                    sensitivity,
                    null,
                    description,
                    uses,
                    inputs,
                    pricingUnits);
        }

        /** Whether the field is an expression over columns rather than one {@code alias.column}. */
        public boolean calculated() {
            return !COLUMN.matcher(expr).matches();
        }

        /** The first table alias the field reads ({@code ""} when none). */
        public String alias() {
            return uses.isEmpty() ? "" : uses.get(0);
        }

        private static List<String> prefix(String expr) {
            int dot = expr.indexOf('.');
            return dot < 0 ? List.of() : List.of(expr.substring(0, dot));
        }
    }
}
