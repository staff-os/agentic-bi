package io.staffos.agent.nlq;

import io.staffos.common.Copies;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import org.jspecify.annotations.Nullable;
import tools.jackson.databind.JsonNode;

/**
 * 大模型生成的结构化问数语义意图。
 *
 * <p>模型仅输出结构化的业务语义意图（绝不输出 SQL），再由确定性程序 {@link SemanticIntentVerifier} 逐项核验目录归属、 权限范围、实体取值、单位量纲、时间语义与
 * SQL 编译结果。
 */
public record SemanticIntent(
        Status status,
        Reason reason,
        String clarification,
        List<String> candidates,
        boolean followUp,
        @Nullable QuerySpec query) {

    public SemanticIntent {
        candidates = Copies.list(candidates);
    }

    public enum Status {
        EXECUTABLE,
        CLARIFY,
        UNSUPPORTED
    }

    public enum Reason {
        NONE,
        MISSING_FIELD,
        AMBIGUOUS_METRIC,
        AMBIGUOUS_DIMENSION,
        AMBIGUOUS_VALUE,
        UNSUPPORTED_JOIN,
        UNSUPPORTED_CALC,
        MISSING_TIME,
        AMBIGUOUS_PERIOD,
        OTHER
    }

    public record RowFilter(
            String field, String op, @Nullable Object value, @Nullable String unit) {}

    public record HavingCondition(
            String field, String op, BigDecimal value, @Nullable String unit) {}

    public record TimeIntent(
            boolean explicit,
            @Nullable String range,
            @Nullable Integer n,
            @Nullable String start,
            @Nullable String end,
            @Nullable String grain,
            @Nullable String compare,
            @Nullable String days) {}

    public record DerivedIntent(String name, String expr) {}

    public record OrderIntent(String field, boolean desc) {}

    public record QuerySpec(
            @Nullable String dataset,
            List<String> metrics,
            List<String> dimensions,
            List<RowFilter> rowFilters,
            String filterLogic,
            List<HavingCondition> having,
            @Nullable TimeIntent time,
            List<DerivedIntent> derived,
            List<OrderIntent> orderBy,
            @Nullable Integer limit,
            boolean detail,
            boolean crossFact) {
        public QuerySpec {
            metrics = Copies.list(metrics);
            dimensions = Copies.list(dimensions);
            rowFilters = Copies.list(rowFilters);
            having = Copies.list(having);
            derived = Copies.list(derived);
            orderBy = Copies.list(orderBy);
            filterLogic = filterLogic == null || filterLogic.isBlank() ? "AND" : filterLogic;
        }
    }

    /** 若返回包含 status 字段，则按结构化语义意图解析；否则返回空以兼容旧版纯 semq/v1 输出。 */
    public static Optional<SemanticIntent> parse(JsonNode root) {
        if (root == null
                || !root.isObject()
                || !root.has("status")
                || !root.get("status").isString()) {
            return Optional.empty();
        }
        Status status = parseStatus(root.path("status").asString(""));
        Reason reason = parseReason(root.path("reason").asString(""));
        String clarification = root.path("clarification").asString("").strip();
        List<String> candidates = readStrings(root.get("candidates"));
        boolean followUp = root.path("follow_up").asBoolean(false);
        JsonNode intentNode = root.get("intent");
        if (intentNode == null || intentNode.isNull()) {
            intentNode = root.get("query");
        }
        QuerySpec query =
                status == Status.EXECUTABLE && intentNode != null && intentNode.isObject()
                        ? parseQuery(intentNode)
                        : null;
        return Optional.of(
                new SemanticIntent(status, reason, clarification, candidates, followUp, query));
    }

    private static Status parseStatus(String raw) {
        return switch (raw.strip().toUpperCase(Locale.ROOT)) {
            case "EXECUTABLE", "READY", "QUERY" -> Status.EXECUTABLE;
            case "UNSUPPORTED", "REFUSE", "DENIED" -> Status.UNSUPPORTED;
            case "CLARIFY", "AMBIGUOUS", "NEEDS_INFO" -> Status.CLARIFY;
            default -> throw new IllegalArgumentException("未知的意图状态: " + raw);
        };
    }

    private static Reason parseReason(String raw) {
        String normalized = raw.strip().toUpperCase(Locale.ROOT);
        if (normalized.isEmpty()) {
            return Reason.NONE;
        }
        for (Reason value : Reason.values()) {
            if (value.name().equals(normalized)) {
                return value;
            }
        }
        return Reason.OTHER;
    }

    private static QuerySpec parseQuery(JsonNode node) {
        String dataset = blankToNull(node.path("dataset").asString(""));
        List<String> metrics = readStrings(node.get("metrics"));
        List<String> dimensions = readStrings(node.get("dimensions"));
        List<RowFilter> rowFilters = readRowFilters(node.get("row_filters"));
        if (rowFilters.isEmpty() && node.has("filters")) {
            rowFilters = readRowFilters(node.get("filters"));
        }
        String filterLogic =
                node.path("filter_logic").asString("AND").strip().toUpperCase(Locale.ROOT);
        if (!"AND".equals(filterLogic) && !"OR".equals(filterLogic)) {
            throw new IllegalArgumentException("不支持的筛选逻辑: " + filterLogic);
        }
        List<HavingCondition> having = readHaving(node.get("having"));
        TimeIntent time = parseTime(node.get("time"));
        List<DerivedIntent> derived = readDerived(node.get("derived"));
        List<OrderIntent> orderBy = readOrderBy(node.get("order_by"));
        Integer limit =
                node.has("limit") && node.get("limit").isNumber()
                        ? node.get("limit").asInt()
                        : null;
        boolean detail = node.path("detail").asBoolean(false);
        boolean crossFact = node.path("cross_fact").asBoolean(false);
        return new QuerySpec(
                dataset,
                metrics,
                dimensions,
                rowFilters,
                filterLogic,
                having,
                time,
                derived,
                orderBy,
                limit,
                detail,
                crossFact);
    }

    private static List<RowFilter> readRowFilters(@Nullable JsonNode node) {
        if (node == null || node.isNull()) {
            return List.of();
        }
        List<RowFilter> out = new ArrayList<>();
        if (node.isArray()) {
            for (JsonNode item : node) {
                addRowFilter(out, item);
            }
        } else if (node.isObject()) {
            addRowFilter(out, node);
        }
        return List.copyOf(out);
    }

    private static void addRowFilter(List<RowFilter> out, JsonNode item) {
        if (!item.isObject()) {
            return;
        }
        String field = item.path("field").asString("").strip();
        String op = normalizeOp(item.path("op").asString(""));
        if (field.isEmpty() || op.isEmpty()) {
            throw new IllegalArgumentException("row_filters 项缺少 field 或 op");
        }
        Object value = readScalarOrList(item.get("value"));
        String unit = blankToNull(item.path("unit").asString(""));
        out.add(new RowFilter(field, op, value, unit));
    }

    private static List<HavingCondition> readHaving(@Nullable JsonNode node) {
        if (node == null || node.isNull()) {
            return List.of();
        }
        List<HavingCondition> out = new ArrayList<>();
        if (node.isArray()) {
            for (JsonNode item : node) {
                addHaving(out, item);
            }
        } else if (node.isObject()) {
            addHaving(out, node);
        }
        return List.copyOf(out);
    }

    private static void addHaving(List<HavingCondition> out, JsonNode item) {
        if (!item.isObject()) {
            return;
        }
        String field = item.path("field").asString("").strip();
        String op = normalizeOp(item.path("op").asString(""));
        JsonNode val = item.get("value");
        if (field.isEmpty() || op.isEmpty() || val == null || val.isNull()) {
            throw new IllegalArgumentException("having 项缺少 field、op 或 value");
        }
        BigDecimal number = parseDecimal(val);
        String unit = blankToNull(item.path("unit").asString(""));
        out.add(new HavingCondition(field, op, number, unit));
    }

    private record ParsedRange(
            @Nullable String range,
            @Nullable Integer n,
            @Nullable String start,
            @Nullable String end) {}

    private static ParsedRange readRange(JsonNode node) {
        String range = null;
        Integer n = readOptionalInt(node, "n");
        String start = blankToNull(node.path("start").asString(""));
        String end = blankToNull(node.path("end").asString(""));
        JsonNode rangeNode = node.get("range");
        if (rangeNode != null && !rangeNode.isNull()) {
            if (rangeNode.isString()) {
                range = blankToNull(rangeNode.asString(""));
            } else if (rangeNode.isObject()) {
                range = blankToNull(rangeNode.path("relative").asString(""));
                if (n == null) {
                    n = readOptionalInt(rangeNode, "n");
                }
                if (start == null) {
                    start = blankToNull(rangeNode.path("start").asString(""));
                }
                if (end == null) {
                    end = blankToNull(rangeNode.path("end").asString(""));
                }
            }
        }
        if ("absolute".equalsIgnoreCase(range)) {
            range = null;
        }
        return new ParsedRange(range, n, start, end);
    }

    private static @Nullable Integer readOptionalInt(JsonNode node, String field) {
        JsonNode child = node.get(field);
        return child != null && child.isNumber() ? child.asInt() : null;
    }

    private static @Nullable String readCompare(@Nullable JsonNode cmpNode) {
        if (cmpNode == null || cmpNode.isNull()) {
            return null;
        }
        if (cmpNode.isString()) {
            return blankToNull(cmpNode.asString(""));
        }
        if (cmpNode.isArray() && !cmpNode.isEmpty()) {
            return blankToNull(cmpNode.get(0).asString(""));
        }
        return null;
    }

    private static @Nullable TimeIntent parseTime(@Nullable JsonNode node) {
        if (node == null || node.isNull() || !node.isObject() || node.isEmpty()) {
            return null;
        }
        ParsedRange parsed = readRange(node);
        String grain = blankToNull(node.path("grain").asString(""));
        String compare = readCompare(node.get("compare"));
        String days = blankToNull(node.path("days").asString(""));
        boolean hasRange = parsed.range() != null || parsed.start() != null || parsed.end() != null;
        boolean explicit =
                node.has("explicit") ? node.path("explicit").asBoolean(hasRange) : hasRange;
        if (!hasRange && grain == null && compare == null && days == null) {
            return null;
        }
        return new TimeIntent(
                explicit,
                parsed.range(),
                parsed.n(),
                parsed.start(),
                parsed.end(),
                grain,
                compare,
                days);
    }

    private static List<DerivedIntent> readDerived(@Nullable JsonNode node) {
        if (node == null || !node.isArray()) {
            return List.of();
        }
        List<DerivedIntent> out = new ArrayList<>();
        for (JsonNode item : node) {
            if (!item.isObject()) {
                continue;
            }
            String name = item.path("name").asString("").strip();
            String expr = item.path("expr").asString("").strip();
            if (!name.isEmpty() && !expr.isEmpty()) {
                out.add(new DerivedIntent(name, expr));
            }
        }
        return List.copyOf(out);
    }

    private static List<OrderIntent> readOrderBy(@Nullable JsonNode node) {
        if (node == null || node.isNull()) {
            return List.of();
        }
        List<OrderIntent> out = new ArrayList<>();
        if (node.isArray()) {
            for (JsonNode item : node) {
                addOrder(out, item);
            }
        } else if (node.isObject()) {
            addOrder(out, node);
        }
        return List.copyOf(out);
    }

    private static void addOrder(List<OrderIntent> out, JsonNode item) {
        if (!item.isObject()) {
            return;
        }
        String field = item.path("field").asString("").strip();
        if (field.isEmpty()) {
            return;
        }
        boolean desc = item.path("desc").asBoolean(true);
        if (item.has("direction")) {
            String dir = item.path("direction").asString("").strip().toLowerCase(Locale.ROOT);
            if ("asc".equals(dir) || "ascending".equals(dir)) {
                desc = false;
            } else if ("desc".equals(dir) || "descending".equals(dir)) {
                desc = true;
            }
        }
        out.add(new OrderIntent(field, desc));
    }

    private static String normalizeOp(String raw) {
        String normalized = raw.strip().toLowerCase(Locale.ROOT);
        if ("not_in".equals(normalized)
                || "not in".equals(normalized)
                || ("not" + "in").equals(normalized)) {
            return "not_in";
        }
        return switch (normalized) {
            case "eq", "=", "==" -> "eq";
            case "ne", "!=", "<>" -> "ne";
            case "in" -> "in";
            case "gt", ">" -> "gt";
            case "gte", ">=" -> "gte";
            case "lt", "<" -> "lt";
            case "lte", "<=" -> "lte";
            case "is_null", "isnull" -> "is_null";
            case "is_not_null", "isnotnull" -> "is_not_null";
            default -> normalized;
        };
    }

    private static @Nullable Object readScalarOrList(@Nullable JsonNode node) {
        if (node == null || node.isNull()) {
            return null;
        }
        if (node.isArray()) {
            List<Object> items = new ArrayList<>();
            for (JsonNode el : node) {
                Object val = readScalarOrList(el);
                if (val != null) {
                    items.add(val);
                }
            }
            return List.copyOf(items);
        }
        if (node.isNumber()) {
            return node.decimalValue();
        }
        if (node.isBoolean()) {
            return node.asBoolean();
        }
        return node.asString("").strip();
    }

    private static BigDecimal parseDecimal(JsonNode val) {
        if (val.isNumber()) {
            return val.decimalValue();
        }
        String text = val.asString("").strip();
        try {
            return new BigDecimal(text);
        } catch (NumberFormatException ex) {
            throw new IllegalArgumentException("无效的数值: " + text, ex);
        }
    }

    private static List<String> readStrings(@Nullable JsonNode node) {
        if (node == null || node.isNull()) {
            return List.of();
        }
        List<String> out = new ArrayList<>();
        if (node.isArray()) {
            for (JsonNode item : node) {
                String text = item.asString("").strip();
                if (!text.isEmpty()) {
                    out.add(text);
                }
            }
        } else if (node.isString()) {
            String text = node.asString("").strip();
            if (!text.isEmpty()) {
                out.add(text);
            }
        }
        return List.copyOf(out);
    }

    private static @Nullable String blankToNull(String value) {
        String s = value.strip();
        return s.isEmpty() ? null : s;
    }
}
