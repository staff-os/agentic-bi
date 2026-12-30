package io.staffos.query.protocol;

import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.query.protocol.SemanticQuery.Derived;
import io.staffos.query.protocol.SemanticQuery.DimensionRef;
import io.staffos.query.protocol.SemanticQuery.MetricRef;
import io.staffos.query.protocol.SemanticQuery.Options;
import io.staffos.query.protocol.SemanticQuery.OrderBy;
import io.staffos.query.protocol.TimeSpec.TimeRange;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Parses and validates {@code semq/v1} JSON. The shape is checked strictly (unknown keys, types and
 * enums are errors) so a model's mistake becomes a precise {@code INVALID_QUERY} instead of a wrong
 * number. A {@code context} block is always dropped: identity comes from the server.
 */
public final class QueryParser {
    /** 改名前的协议名，结构与现行版本相同。已保存的看板、历史版本和已验证问句仍可能带着它，读入后一律换成现行名称。 */
    private static final String FORMER_VERSION = "sq/1";

    static final Set<String> TOP_KEYS =
            Set.of(
                    "version",
                    "dataset",
                    "metrics",
                    "derived",
                    "dimensions",
                    "filters",
                    "having",
                    "time",
                    "order_by",
                    "limit",
                    "options",
                    "context");
    static final Set<String> OPS =
            Set.of(
                    "eq",
                    "ne",
                    "in",
                    "not_in",
                    "gt",
                    "gte",
                    "lt",
                    "lte",
                    "between",
                    "like",
                    "is_null",
                    "lt_field",
                    "eq_field",
                    "ne_field",
                    "gt_field",
                    "lte_field",
                    "gte_field");
    static final Set<String> GRAINS = Set.of("day", "week", "month", "quarter", "year");
    static final Set<String> DAYS = Set.of(TimeSpec.WORKDAY, TimeSpec.OFFDAY, TimeSpec.HOLIDAY);
    static final Set<String> COMPARES = Set.of("yoy", "mom", "wow", "dod", TimeSpec.POP);
    static final Set<String> RELATIVE =
            Set.of(
                    "all_records",
                    "today",
                    "yesterday",
                    "this_week",
                    "last_week",
                    "last_n_days",
                    "last_n_weeks",
                    "this_month",
                    "last_month",
                    "last_n_months",
                    "this_quarter",
                    "last_quarter",
                    "this_year",
                    "last_year",
                    "ytd");
    static final Set<String> ROLLUPS = Set.of("none", "total", "detail");
    static final Set<String> CACHE = Set.of("prefer", "bypass", "only");

    private static final JsonMapper MAPPER = JsonMapper.builder().build();

    /** Parses JSON text. */
    public SemanticQuery parse(String json) {
        JsonNode root;
        try {
            root = MAPPER.readTree(json);
        } catch (JacksonException e) {
            throw invalid("Query is not valid JSON: " + e.getOriginalMessage());
        }
        return parse(root);
    }

    /** Parses a JSON tree. */
    public SemanticQuery parse(JsonNode root) {
        if (!root.isObject()) {
            throw invalid("Query must be a JSON object");
        }
        keys(root, TOP_KEYS, "query");
        String version = text(root, "version", true);
        if (!SemanticQuery.VERSION.equals(version) && !FORMER_VERSION.equals(version)) {
            throw invalid("Unsupported protocol version " + version + "; expected semq/v1");
        }
        List<MetricRef> metrics = new ArrayList<>();
        for (JsonNode m : array(root, "metrics")) {
            metrics.add(metric(m));
        }
        if (metrics.isEmpty()) {
            throw invalid("metrics must contain at least one metric");
        }
        List<Derived> derived = new ArrayList<>();
        for (JsonNode d : array(root, "derived")) {
            keys(d, Set.of("name", "expr"), "derived");
            derived.add(new Derived(text(d, "name", true), text(d, "expr", true)));
        }
        List<DimensionRef> dims = new ArrayList<>();
        for (JsonNode d : array(root, "dimensions")) {
            dims.add(dimension(d));
        }
        List<OrderBy> order = new ArrayList<>();
        for (JsonNode o : array(root, "order_by")) {
            keys(o, Set.of("field", "desc"), "order_by");
            order.add(new OrderBy(text(o, "field", true), o.path("desc").asBoolean(false)));
        }
        Integer limit = null;
        if (root.has("limit")) {
            JsonNode l = root.get("limit");
            if (!l.isIntegralNumber() || l.asInt() < 1) {
                throw invalid("limit must be a positive integer");
            }
            limit = l.asInt();
        }
        return new SemanticQuery(
                SemanticQuery.VERSION,
                text(root, "dataset", false),
                metrics,
                derived,
                dims,
                root.has("filters") ? filter(root.get("filters"), "filters") : null,
                root.has("having") ? filter(root.get("having"), "having") : null,
                root.has("time") ? time(root.get("time")) : null,
                order,
                limit,
                root.has("options") ? options(root.get("options")) : null);
    }

    private static MetricRef metric(JsonNode m) {
        if (m.isString()) {
            return MetricRef.of(m.asString());
        }
        keys(m, Set.of("metric", "caliber", "alias", "projection"), "metric");
        SemanticQuery.Projection projection = null;
        if (m.has("projection")) {
            var p = m.get("projection");
            keys(p, Set.of("operation", "field", "value"), "projection");
            projection =
                    new SemanticQuery.Projection(
                            text(p, "operation", true),
                            text(p, "field", true),
                            text(p, "value", false));
        }
        return new MetricRef(
                text(m, "metric", true),
                text(m, "caliber", false),
                text(m, "alias", false),
                projection);
    }

    private static DimensionRef dimension(JsonNode d) {
        if (d.isString()) {
            return DimensionRef.of(d.asString());
        }
        keys(d, Set.of("dimension", "level", "alias"), "dimension");
        return new DimensionRef(
                text(d, "dimension", true), text(d, "level", false), text(d, "alias", false));
    }

    private FilterNode filter(JsonNode n, String where) {
        if (!n.isObject()) {
            throw invalid(where + " must be an object");
        }
        if (n.has("and") || n.has("or")) {
            String k = n.has("and") ? "and" : "or";
            keys(n, Set.of(k), where);
            List<FilterNode> children = new ArrayList<>();
            for (JsonNode c : array(n, k)) {
                children.add(filter(c, where));
            }
            if (children.isEmpty()) {
                throw invalid(where + "." + k + " must not be empty");
            }
            return "and".equals(k)
                    ? new FilterNode(children, null, null, null, null)
                    : new FilterNode(null, children, null, null, null);
        }
        keys(n, Set.of("field", "op", "value"), where);
        String op = text(n, "op", true);
        if (!OPS.contains(op)) {
            throw invalid(
                    where + ": operator " + op + " is not one of " + new java.util.TreeSet<>(OPS));
        }
        Object value = value(n.get("value"));
        checkArity(where, op, value);
        var leaf = FilterNode.leaf(text(n, "field", true), op, value);
        if (leaf.comparesFields()
                && (!"filters".equals(where) || !(value instanceof String key) || key.isBlank())) {
            throw invalid("逐行比较只能在记录筛选中使用，右侧须为字段标识");
        }
        return leaf;
    }

    private static void checkArity(String where, String op, @Nullable Object value) {
        switch (op) {
            case "in", "not_in" -> {
                if (!(value instanceof List<?> l) || l.isEmpty()) {
                    throw invalid(where + ": " + op + " needs a non-empty list");
                }
            }
            case "between" -> {
                if (!(value instanceof List<?> l) || l.size() != 2) {
                    throw invalid(where + ": between needs [low, high]");
                }
            }
            case "is_null" -> {
                if (!(value instanceof Boolean)) {
                    throw invalid(where + ": is_null needs true or false");
                }
            }
            default -> {
                if (value == null || value instanceof List<?>) {
                    throw invalid(where + ": " + op + " needs one value");
                }
            }
        }
    }

    private static @Nullable Object value(@Nullable JsonNode v) {
        if (v == null || v.isNull()) {
            return null;
        }
        if (v.isArray()) {
            List<Object> out = new ArrayList<>();
            for (JsonNode x : v) {
                Object o = value(x);
                if (o == null || o instanceof List<?>) {
                    throw invalid("list values must be scalars");
                }
                out.add(o);
            }
            return out;
        }
        if (v.isBoolean()) {
            return v.asBoolean();
        }
        if (v.isIntegralNumber()) {
            return v.asLong();
        }
        if (v.isNumber()) {
            return v.decimalValue();
        }
        if (v.isString()) {
            return v.asString();
        }
        throw invalid("unsupported value " + v);
    }

    private static TimeSpec time(JsonNode t) {
        keys(
                t,
                Set.of("field", "grain", "range", "compare", "timezone", "calendar", "days"),
                "time");
        String grain = text(t, "grain", false);
        if (grain != null && !GRAINS.contains(grain)) {
            throw invalid(
                    "time.grain " + grain + " is not one of " + new java.util.TreeSet<>(GRAINS));
        }
        List<String> compare = new ArrayList<>();
        JsonNode c = t.get("compare");
        if (c != null) {
            for (JsonNode x : c.isArray() ? c : mapperArray(c)) {
                if (!x.isString() || !COMPARES.contains(x.asString())) {
                    throw invalid(
                            "time.compare "
                                    + x
                                    + " is not one of "
                                    + new java.util.TreeSet<>(COMPARES));
                }
                compare.add(x.asString());
            }
        }
        String calendar = text(t, "calendar", false);
        if (calendar != null && !Set.of("natural", "fiscal").contains(calendar)) {
            throw invalid("time.calendar must be natural or fiscal");
        }
        String tz = text(t, "timezone", false);
        if (tz != null) {
            try {
                java.time.ZoneId.of(tz);
            } catch (java.time.DateTimeException e) {
                throw invalid("time.timezone " + tz + " is not a valid zone");
            }
        }
        String days = text(t, "days", false);
        if (days != null && !DAYS.contains(days)) {
            throw invalid("time.days " + days + " is not one of " + new java.util.TreeSet<>(DAYS));
        }
        return new TimeSpec(
                text(t, "field", false),
                grain,
                t.has("range") ? range(t.get("range")) : null,
                compare,
                tz,
                calendar,
                days);
    }

    private static Iterable<JsonNode> mapperArray(JsonNode single) {
        return List.of(single);
    }

    private static TimeRange range(JsonNode r) {
        if (r.isString()) {
            return relative(r.asString(), null);
        }
        keys(r, Set.of("relative", "n", "start", "end", "last_year"), "time.range");
        if (r.has("relative")) {
            if (r.has("last_year")) {
                throw invalid("time.range last_year needs start and end");
            }
            Integer n = r.has("n") ? r.get("n").asInt() : null;
            return relative(r.get("relative").asString(), n);
        }
        TimeSpec.Span days = span(r);
        JsonNode earlier = r.get("last_year");
        if (earlier == null || earlier.isNull()) {
            return TimeRange.absolute(days.start(), days.end());
        }
        keys(earlier, Set.of("start", "end"), "time.range.last_year");
        TimeSpec.Span lastYear = span(earlier);
        if (!lastYear.end().isBefore(days.start())) {
            throw invalid("time.range last_year must be before the range");
        }
        return new TimeRange(null, null, days.start(), days.end(), lastYear);
    }

    private static TimeSpec.Span span(JsonNode r) {
        try {
            LocalDate start = LocalDate.parse(text(r, "start", true));
            LocalDate end = LocalDate.parse(text(r, "end", true));
            if (end.isBefore(start)) {
                throw invalid("time.range end is before start");
            }
            return new TimeSpec.Span(start, end);
        } catch (DateTimeParseException e) {
            throw invalid("time.range dates must be YYYY-MM-DD");
        }
    }

    private static TimeRange relative(String name, @Nullable Integer n) {
        if (!RELATIVE.contains(name)) {
            throw invalid(
                    "time.range " + name + " is not one of " + new java.util.TreeSet<>(RELATIVE));
        }
        if (name.startsWith("last_n_") && (n == null || n < 1 || n > 3660)) {
            throw invalid("time.range " + name + " needs n between 1 and 3660");
        }
        return TimeRange.relative(name, n);
    }

    private static Options options(JsonNode o) {
        keys(o, Set.of("rollup", "null_fill", "cache", "timeout_ms"), "options");
        String rollup = text(o, "rollup", false);
        String cache = text(o, "cache", false);
        if (rollup != null && !ROLLUPS.contains(rollup)) {
            throw invalid("options.rollup must be none, total or detail");
        }
        if (cache != null && !CACHE.contains(cache)) {
            throw invalid("options.cache must be prefer, bypass or only");
        }
        return new Options(
                rollup == null ? "none" : rollup,
                o.has("null_fill") ? o.get("null_fill").asDouble() : null,
                cache == null ? "prefer" : cache,
                o.has("timeout_ms") ? o.get("timeout_ms").asInt() : null);
    }

    private static Iterable<JsonNode> array(JsonNode n, String key) {
        JsonNode a = n.get(key);
        if (a == null || a.isNull()) {
            return List.of();
        }
        if (!a.isArray()) {
            throw invalid(key + " must be an array");
        }
        return a;
    }

    private static @Nullable String text(JsonNode n, String key, boolean required) {
        JsonNode v = n.get(key);
        if (v == null || v.isNull()) {
            if (required) {
                throw invalid(key + " is required");
            }
            return null;
        }
        if (!v.isString() || v.asString().isBlank()) {
            throw invalid(key + " must be a non-empty string");
        }
        return v.asString();
    }

    private static void keys(JsonNode n, Set<String> allowed, String where) {
        if (!n.isObject()) {
            throw invalid(where + " must be an object");
        }
        for (Map.Entry<String, JsonNode> e : n.properties()) {
            if (!allowed.contains(e.getKey())) {
                throw invalid(
                        where
                                + ": unknown key '"
                                + e.getKey()
                                + "'; allowed "
                                + new java.util.TreeSet<>(allowed));
            }
        }
    }

    private static BiException invalid(String message) {
        return new BiException(ErrorCode.INVALID_QUERY, message);
    }
}
