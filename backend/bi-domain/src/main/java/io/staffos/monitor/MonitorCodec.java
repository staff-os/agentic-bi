package io.staffos.monitor;

import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.dashboard.DashboardCodec;
import io.staffos.dashboard.FilterState;
import io.staffos.monitor.MonitorRun.RecipientResult;
import io.staffos.monitor.MonitorSpec.AlertSpec;
import io.staffos.monitor.MonitorSpec.SubscriptionSpec;
import io.staffos.query.protocol.TimeSpec.TimeRange;
import java.time.DayOfWeek;
import java.time.LocalTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import tools.jackson.core.JacksonException;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Reads and writes subscriptions and alert rules as JSON, for the API and for storage. Unknown keys
 * are rejected; messages say which field is wrong.
 */
public final class MonitorCodec {
    private static final Set<String> SUB_KEYS =
            Set.of(
                    "type",
                    "dashboard",
                    "widgets",
                    "filters",
                    "cadence",
                    "recipients",
                    "channels",
                    "skipEmpty",
                    "readiness");
    private static final Set<String> ALERT_KEYS =
            Set.of(
                    "type",
                    "metric",
                    "grain",
                    "where",
                    "splitBy",
                    "condition",
                    "match",
                    "conditions",
                    "time",
                    "recipients",
                    "channels",
                    "readiness",
                    "analyze");
    private static final Set<String> READINESS_KEYS = Set.of("wait", "maxHours", "onTimeout");
    private static final Set<String> CADENCE_KEYS = Set.of("every", "days", "day", "time");
    private static final Set<String> CONDITION_KEYS =
            Set.of("kind", "op", "value", "compare", "direction", "percent");
    private static final Map<String, DayOfWeek> DAYS = new LinkedHashMap<>();

    static {
        for (DayOfWeek d : DayOfWeek.values()) {
            DAYS.put(d.name().substring(0, 3), d);
        }
    }

    private final JsonMapper mapper = JsonMapper.builder().build();
    private final DashboardCodec dashboards;

    public MonitorCodec(DashboardCodec dashboards) {
        this.dashboards = dashboards;
    }

    // ------------------------------------------------------------------ specs

    public String write(MonitorSpec spec) {
        return mapper.writeValueAsString(tree(spec));
    }

    /** The spec as the API returns and accepts it. */
    public JsonNode tree(MonitorSpec spec) {
        ObjectNode n = mapper.createObjectNode();
        if (spec instanceof SubscriptionSpec s) {
            n.put("type", "subscription");
            n.put("dashboard", s.dashboard());
            strings(n.putArray("widgets"), s.widgets());
            ObjectNode f = n.putObject("filters");
            TimeRange t = s.filters().time();
            if (t != null) {
                range(f.putObject("time"), t);
            }
            ObjectNode dims = f.putObject("dimensions");
            s.filters().dimensions().forEach((k, v) -> strings(dims.putArray(k), v));
            ObjectNode c = n.putObject("cadence");
            Cadence cad = s.cadence();
            c.put("every", cad.every().name().toLowerCase(Locale.ROOT));
            strings(
                    c.putArray("days"),
                    cad.days().stream().map(d -> d.name().substring(0, 3)).toList());
            c.put("day", cad.dayOfMonth());
            c.put("time", hhmm(cad.time()));
            n.put("skipEmpty", s.skipEmpty());
        } else if (spec instanceof AlertSpec a) {
            n.put("type", "alert");
            n.put("metric", a.metric());
            n.put("grain", a.grain().name().toLowerCase(Locale.ROOT));
            ObjectNode w = n.putObject("where");
            a.where().forEach((k, v) -> strings(w.putArray(k), v));
            if (a.splitBy() != null) {
                n.put("splitBy", a.splitBy());
            }
            ConditionGroup g = a.conditions();
            if (g.single()) {
                condition(n.putObject("condition"), g.items().get(0));
            } else {
                n.put("match", g.match().name().toLowerCase(Locale.ROOT));
                ArrayNode items = n.putArray("conditions");
                g.items().forEach(c -> condition(items.addObject(), c));
            }
            n.put("time", hhmm(a.time()));
            if (a.analyze()) {
                // 未启用时不写，已有规则的存储格式不变。
                n.put("analyze", true);
            }
        }
        strings(n.putArray("recipients"), spec.recipients());
        strings(
                n.putArray("channels"),
                spec.channels().stream()
                        .sorted()
                        .map(c -> c.name().toLowerCase(Locale.ROOT))
                        .toList());
        ObjectNode r = n.putObject("readiness");
        r.put("wait", spec.readiness().hold());
        r.put("maxHours", spec.readiness().maxHours());
        r.put("onTimeout", spec.readiness().onTimeout().name().toLowerCase(Locale.ROOT));
        return n;
    }

    private static void condition(ObjectNode n, Condition c) {
        n.put("kind", c.kind().name().toLowerCase(Locale.ROOT));
        if (c.kind() == Condition.Kind.THRESHOLD) {
            n.put("op", c.op());
            n.put("value", c.value());
            return;
        }
        if (c.kind() == Condition.Kind.CHANGE) {
            n.put("compare", c.compare());
        }
        Condition.Direction d = c.direction();
        n.put("direction", d == null ? "either" : d.name().toLowerCase(Locale.ROOT));
        if (c.kind() == Condition.Kind.CHANGE) {
            n.put("percent", c.percent());
        }
    }

    public MonitorSpec read(String json) {
        return spec(tree(json));
    }

    public JsonNode tree(String json) {
        try {
            return mapper.readTree(json);
        } catch (JacksonException e) {
            throw invalid("", "请求不是合法的 JSON");
        }
    }

    /**
     * A name and a spec, as sent to create or change an item.
     *
     * @param name the item's name
     * @param spec what it does
     */
    public record Named(String name, MonitorSpec spec) {}

    /** Reads {@code {"name": ..., "spec": {...}}}. */
    public Named named(String json) {
        JsonNode n = tree(json);
        if (!n.isObject()) {
            throw invalid("", "需要一个对象");
        }
        keys(n, Set.of("name", "spec"), "");
        JsonNode spec = n.get("spec");
        if (spec == null) {
            throw invalid("spec", "缺少 spec");
        }
        return new Named(
                java.util.Objects.requireNonNullElse(text(n, "name", false), ""), spec(spec));
    }

    public MonitorSpec spec(JsonNode n) {
        if (!n.isObject()) {
            throw invalid("", "需要一个对象");
        }
        String type = req(n, "type");
        return switch (type) {
            case "subscription" -> subscription(n);
            case "alert" -> alert(n);
            default -> throw invalid("type", "未知类型：" + type);
        };
    }

    private SubscriptionSpec subscription(JsonNode n) {
        keys(n, SUB_KEYS, "");
        JsonNode f = n.path("filters");
        FilterState filters = FilterState.NONE;
        if (!f.isMissingNode() && !f.isNull()) {
            keys(f, Set.of("time", "dimensions"), "filters");
            filters = dashboards.state(f);
        }
        return new SubscriptionSpec(
                req(n, "dashboard"),
                list(n.path("widgets"), "widgets"),
                filters,
                cadence(n.path("cadence")),
                list(n.path("recipients"), "recipients"),
                channels(n.path("channels")),
                n.path("skipEmpty").asBoolean(true),
                readiness(n.path("readiness")));
    }

    private AlertSpec alert(JsonNode n) {
        keys(n, ALERT_KEYS, "");
        String grain = req(n, "grain");
        Grain g;
        try {
            g = Grain.valueOf(grain.toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw invalid("grain", "检查周期只能是 day、week 或 month");
        }
        Map<String, List<String>> where = new LinkedHashMap<>();
        JsonNode w = n.path("where");
        if (!w.isMissingNode() && !w.isNull()) {
            if (!w.isObject()) {
                throw invalid("where", "需要一个对象");
            }
            for (Map.Entry<String, JsonNode> e : w.properties()) {
                where.put(e.getKey(), list(e.getValue(), "where." + e.getKey()));
            }
        }
        return new AlertSpec(
                req(n, "metric"),
                g,
                where,
                text(n, "splitBy", false),
                conditions(n),
                time(n, "time"),
                list(n.path("recipients"), "recipients"),
                channels(n.path("channels")),
                readiness(n.path("readiness")),
                flag(n, "analyze"));
    }

    private static boolean flag(JsonNode n, String field) {
        JsonNode v = n.path(field);
        if (v.isMissingNode() || v.isNull()) {
            return false;
        }
        if (!v.isBoolean()) {
            throw invalid(field, "「" + field + "」只能是 true 或 false");
        }
        return v.asBoolean();
    }

    /** Missing means the item predates readiness and never waits. */
    private Readiness readiness(JsonNode r) {
        if (r.isMissingNode() || r.isNull()) {
            return Readiness.NONE;
        }
        if (!r.isObject()) {
            throw invalid("readiness", "需要一个对象");
        }
        keys(r, READINESS_KEYS, "readiness");
        int hours = r.path("maxHours").asInt(Readiness.DEFAULT.maxHours());
        if (!Readiness.HOURS.contains(hours)) {
            throw invalid("readiness.maxHours", "最长等待只能是 1、2、4 或 8 小时");
        }
        String timeout = r.path("onTimeout").asString("send");
        Readiness.OnTimeout on;
        try {
            on = Readiness.OnTimeout.valueOf(timeout.toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw invalid("readiness.onTimeout", "超时处理只能是 send 或 skip");
        }
        return new Readiness(r.path("wait").asBoolean(false), hours, on);
    }

    private Cadence cadence(JsonNode c) {
        if (!c.isObject()) {
            throw invalid("cadence", "缺少推送周期");
        }
        keys(c, CADENCE_KEYS, "cadence");
        String every = req(c, "every");
        LocalTime time = time(c, "time");
        return switch (every) {
            case "day" -> Cadence.daily(time);
            case "week" -> {
                List<DayOfWeek> days = new ArrayList<>();
                for (String d : list(c.path("days"), "cadence.days")) {
                    DayOfWeek dw = DAYS.get(d.toUpperCase(Locale.ROOT));
                    if (dw == null) {
                        throw invalid("cadence.days", "不认识的星期：" + d);
                    }
                    days.add(dw);
                }
                yield Cadence.weekly(days, time);
            }
            case "month" -> {
                JsonNode d = c.path("day");
                if (!d.isIntegralNumber()) {
                    throw invalid("cadence.day", "每月推送需要指定日期");
                }
                yield Cadence.monthly(d.asInt(), time);
            }
            default -> throw invalid("cadence.every", "推送周期只能是 day、week 或 month");
        };
    }

    /** One {@code condition}, or {@code match} with a flat list of {@code conditions}. */
    private static ConditionGroup conditions(JsonNode n) {
        JsonNode many = n.path("conditions");
        if (many.isMissingNode() || many.isNull()) {
            if (n.hasNonNull("match")) {
                throw invalid("match", "match 只能和 conditions 一起使用");
            }
            return ConditionGroup.of(condition(n.path("condition"), "condition"));
        }
        if (n.hasNonNull("condition")) {
            throw invalid("condition", "condition 和 conditions 只能填写一个");
        }
        if (!many.isArray()) {
            throw invalid("conditions", "需要一个数组");
        }
        ConditionGroup.Match match;
        try {
            match = ConditionGroup.Match.valueOf(req(n, "match").toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw invalid("match", "条件关系只能是 all 或 any");
        }
        List<Condition> items = new ArrayList<>();
        for (JsonNode c : many) {
            items.add(condition(c, "conditions[" + items.size() + "]"));
        }
        return new ConditionGroup(match, items);
    }

    private static Condition condition(JsonNode c, String field) {
        if (!c.isObject()) {
            throw invalid(field, "缺少告警条件");
        }
        keys(c, CONDITION_KEYS, field);
        String kind = req(c, "kind");
        return switch (kind) {
            case "threshold" -> {
                JsonNode v = c.path("value");
                if (!v.isNumber()) {
                    throw invalid(field + ".value", "阈值需要是数字");
                }
                yield Condition.threshold(req(c, "op"), v.asDouble());
            }
            case "change" -> {
                JsonNode p = c.path("percent");
                if (!p.isNumber()) {
                    throw invalid(field + ".percent", "变化幅度需要是数字");
                }
                yield Condition.change(req(c, "compare"), direction(c, field), p.asDouble());
            }
            case "anomaly" -> Condition.anomaly(direction(c, field));
            default -> throw invalid(field + ".kind", "条件只能是 threshold、change 或 anomaly");
        };
    }

    private static Condition.Direction direction(JsonNode c, String field) {
        try {
            return Condition.Direction.valueOf(
                    c.path("direction").asString("either").toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw invalid(field + ".direction", "方向只能是 down、up 或 either");
        }
    }

    private static Set<Channel> channels(JsonNode n) {
        Set<Channel> out = new LinkedHashSet<>();
        for (String c : list(n, "channels")) {
            try {
                out.add(Channel.valueOf(c.toUpperCase(Locale.ROOT)));
            } catch (IllegalArgumentException e) {
                throw invalid("channels", "不支持的渠道：" + c);
            }
        }
        return out;
    }

    private static LocalTime time(JsonNode n, String field) {
        String t = req(n, field);
        try {
            return LocalTime.parse(t);
        } catch (DateTimeParseException e) {
            throw invalid(field, "时刻格式应为 HH:mm");
        }
    }

    // ------------------------------------------------------------------ bodies and runs

    public String writeBody(MessageBody body) {
        return mapper.writeValueAsString(body);
    }

    public MessageBody readBody(String json) {
        return mapper.readValue(json, MessageBody.class);
    }

    public String writeResults(List<RecipientResult> results) {
        return mapper.writeValueAsString(results);
    }

    public List<RecipientResult> readResults(String json) {
        return mapper.readValue(json, new TypeReference<List<RecipientResult>>() {});
    }

    // ------------------------------------------------------------------ helpers

    private static void range(ObjectNode n, TimeRange t) {
        if (t.relative() != null) {
            n.put("relative", t.relative());
        }
        if (t.n() != null) {
            n.put("n", t.n());
        }
        if (t.start() != null) {
            n.put("start", String.valueOf(t.start()));
        }
        if (t.end() != null) {
            n.put("end", String.valueOf(t.end()));
        }
    }

    private static String hhmm(LocalTime t) {
        return String.format(Locale.ROOT, "%02d:%02d", t.getHour(), t.getMinute());
    }

    private static void strings(ArrayNode a, List<String> values) {
        values.forEach(a::add);
    }

    private static List<String> list(JsonNode n, String field) {
        if (n.isMissingNode() || n.isNull()) {
            return List.of();
        }
        if (!n.isArray()) {
            throw invalid(field, "需要一个字符串数组");
        }
        List<String> out = new ArrayList<>();
        for (JsonNode v : n) {
            if (!v.isString() || v.asString().isBlank()) {
                throw invalid(field, "需要一个字符串数组");
            }
            out.add(v.asString().strip());
        }
        return out;
    }

    private static String req(JsonNode n, String field) {
        return java.util.Objects.requireNonNull(text(n, field, true));
    }

    private static @Nullable String text(JsonNode n, String field, boolean required) {
        JsonNode v = n.path(field);
        if (v.isMissingNode() || v.isNull() || (v.isString() && v.asString().isBlank())) {
            if (required) {
                throw invalid(field, "缺少「" + field + "」");
            }
            return null;
        }
        if (!v.isString()) {
            throw invalid(field, "「" + field + "」需要是字符串");
        }
        return v.asString().strip();
    }

    private static void keys(JsonNode n, Set<String> allowed, String where) {
        for (String k : n.propertyNames()) {
            if (!allowed.contains(k)) {
                throw invalid(where.isEmpty() ? k : where + "." + k, "不认识的字段：" + k);
            }
        }
    }

    static BiException invalid(String field, String message) {
        return new BiException(ErrorCode.INVALID_REQUEST, message, Map.of("field", field));
    }
}
