package io.staffos.query.protocol;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * A semantic query, protocol {@code semq/v1}. Models produce this instead of SQL; the compiler
 * turns it into SQL with calibers, joins, time ranges and permissions applied.
 *
 * @param version protocol version, {@code semq/v1}
 * @param dataset optional dataset key; derived when absent
 * @param metrics at least one metric
 * @param derived computations over this query's metrics
 * @param dimensions group-by dimensions (time goes in {@code time})
 * @param filters condition tree on dimensions and fields
 * @param having condition tree on aggregated metrics
 * @param time time field, grain, range and comparisons
 * @param orderBy sort keys over output columns
 * @param limit row limit; default and maximum come from the tenant's quota
 * @param options rollup, null fill, cache and timeout
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record SemanticQuery(
        String version,
        @Nullable String dataset,
        List<MetricRef> metrics,
        List<Derived> derived,
        List<DimensionRef> dimensions,
        @Nullable FilterNode filters,
        @Nullable FilterNode having,
        @Nullable TimeSpec time,
        @JsonProperty("order_by") List<OrderBy> orderBy,
        @Nullable Integer limit,
        @Nullable Options options) {

    public static final String VERSION = "semq/v1";

    public SemanticQuery {
        metrics = io.staffos.common.Copies.list(metrics);
        derived = io.staffos.common.Copies.list(derived);
        dimensions = io.staffos.common.Copies.list(dimensions);
        orderBy = io.staffos.common.Copies.list(orderBy);
    }

    /** Options with defaults applied. */
    public Options effectiveOptions() {
        return options == null ? Options.DEFAULTS : options;
    }

    /** 明细必须显式声明，不能依靠分组字段恰好唯一来模拟。 */
    public boolean detailRows() {
        return "detail".equals(effectiveOptions().rollup());
    }

    /** 需要完整筛选树或专用换算的查询不能简化成一个普通指标。 */
    public boolean needsFullCalculation() {
        if (derived.stream().anyMatch(d -> d.name().startsWith("converted_"))) {
            return true;
        }
        return filters != null && filters.leaves().stream().anyMatch(FilterNode::comparesFields)
                || derived.stream()
                        .anyMatch(d ->
                                "per_quantity".equals(d.name())
                                        || "calculated_value".equals(d.name()));
    }

    /** 从当前查询起步，只有显式设置的字段才会改变。构建时经原构造器复制集合。 */
    public Editor edit() {
        return new Editor(this);
    }

    public SemanticQuery withTime(TimeSpec next) {
        return edit().time(next).build();
    }

    public SemanticQuery withLimit(int rows) {
        return edit().limit(rows).build();
    }

    public static final class Editor {
        private String version;
        private @Nullable String dataset;
        private List<MetricRef> metrics;
        private List<Derived> derived;
        private List<DimensionRef> dimensions;
        private @Nullable FilterNode filters;
        private @Nullable FilterNode having;
        private @Nullable TimeSpec time;
        private List<OrderBy> orderBy;
        private @Nullable Integer limit;
        private @Nullable Options options;

        private Editor(SemanticQuery source) {
            version = source.version();
            dataset = source.dataset();
            metrics = source.metrics();
            derived = source.derived();
            dimensions = source.dimensions();
            filters = source.filters();
            having = source.having();
            time = source.time();
            orderBy = source.orderBy();
            limit = source.limit();
            options = source.options();
        }

        public Editor version(String value) {
            version = value;
            return this;
        }

        public Editor dataset(@Nullable String value) {
            dataset = value;
            return this;
        }

        public Editor metrics(List<MetricRef> value) {
            metrics = value;
            return this;
        }

        public Editor derived(List<Derived> value) {
            derived = value;
            return this;
        }

        public Editor dimensions(List<DimensionRef> value) {
            dimensions = value;
            return this;
        }

        public Editor filters(@Nullable FilterNode value) {
            filters = value;
            return this;
        }

        public Editor having(@Nullable FilterNode value) {
            having = value;
            return this;
        }

        public Editor time(@Nullable TimeSpec value) {
            time = value;
            return this;
        }

        public Editor orderBy(List<OrderBy> value) {
            orderBy = value;
            return this;
        }

        public Editor limit(@Nullable Integer value) {
            limit = value;
            return this;
        }

        public Editor options(@Nullable Options value) {
            options = value;
            return this;
        }

        public SemanticQuery build() {
            return new SemanticQuery(
                    version,
                    dataset,
                    metrics,
                    derived,
                    dimensions,
                    filters,
                    having,
                    time,
                    orderBy,
                    limit,
                    options);
        }
    }

    /**
     * A metric reference.
     *
     * @param metric metric key (or a name or synonym, resolved by the binder)
     * @param caliber explicit caliber id, e.g. {@code pay_cvr@v2}
     * @param alias display label
     * @param projection 临时均值或条件子集，保留原始指标引用以便每次重查权限
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record MetricRef(
            String metric,
            @Nullable String caliber,
            @Nullable String alias,
            @Nullable Projection projection) {
        public MetricRef(String metric, @Nullable String caliber, @Nullable String alias) {
            this(metric, caliber, alias, null);
        }

        public static MetricRef of(String key) {
            return new MetricRef(key, null, null);
        }
    }

    /** average 绑定非敏感数值字段，subset 绑定维度及一个值，row_cost、weighted_price 绑定单价字段和已授权的单价指标键。 */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Projection(String operation, String field, @Nullable String value) {
        public static final String COLUMN = "projected_measure";

        public boolean pricing() {
            return "row_cost".equals(operation) || "weighted_price".equals(operation);
        }
    }

    /**
     * A dimension reference.
     *
     * @param dimension dimension key (or name or synonym)
     * @param level a finer dimension in the same hierarchy, e.g. province under area
     * @param alias display label
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record DimensionRef(String dimension, @Nullable String level, @Nullable String alias) {
        public static DimensionRef of(String key) {
            return new DimensionRef(key, null, null);
        }
    }

    /**
     * A derived computation, e.g. {@code gmv / order_cnt}.
     *
     * @param name output column name
     * @param expr arithmetic over metrics of this query, one of {@code share(m)}, {@code daily(m)},
     *     {@code vs_average(m)}, {@code rank_top(m)}, {@code rank_bottom(m)}, {@code falls(m, 3)},
     *     {@code rises(m, 3)} and {@code delta(m)} over a single metric, or {@code ratio(a, b)}
     */
    public record Derived(String name, String expr) {}

    /**
     * Sort key.
     *
     * @param field output column: dimension, metric, alias, derived or compare name
     * @param desc descending when true
     */
    public record OrderBy(String field, boolean desc) {}

    /**
     * Query options.
     *
     * @param rollup none, total or detail
     * @param nullFill value for empty metric cells, or null
     * @param cache prefer, bypass or only
     * @param timeoutMs execution timeout; capped by the quota
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Options(
            String rollup, @Nullable Double nullFill, String cache, @Nullable Integer timeoutMs) {
        public static final Options DEFAULTS = new Options("none", null, "prefer", null);
    }
}
