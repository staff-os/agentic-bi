package io.staffos.app.eval;

import io.staffos.query.protocol.TimeSpec;
import io.staffos.query.time.TimeResolver;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;
import org.jspecify.annotations.Nullable;
import tools.jackson.databind.JsonNode;

/**
 * Compares what the user got with the label. Conditions are read from the executed query rather
 * than its description, and periods are compared as dates, so equivalent queries score the same.
 */
final class Scorer {
    private final TimeResolver time;

    Scorer(TimeResolver time) {
        this.time = time;
    }

    /** How a question ended. */
    enum Outcome {
        /** As labelled. */
        CORRECT,
        /** Numbers were shown for something the user did not ask, or should not have got. */
        WRONG_ANSWER,
        /** No wrong numbers, but not the labelled reaction either. */
        MISSED
    }

    /**
     * The judgement on one question.
     *
     * @param why what differs from the label; empty when correct
     */
    record Verdict(Outcome outcome, String why) {}

    /**
     * @param type type of the last meaningful event of the turn
     * @param reply its payload
     */
    Verdict score(Question q, String type, JsonNode reply) {
        List<String> diff = new ArrayList<>();
        boolean answered = type.equals("answer") && hasFigures(reply.path("result"));
        // 查询正确但没有符合条件的数据，如实说明也算答对。
        boolean queried = type.equals("answer");
        if (q.answer() != null && (queried || q.ask() == null)) {
            if (!queried) {
                return new Verdict(Outcome.MISSED, "应直接回答，实际为 " + type + "：" + shown(type, reply));
            }
            query(q.answer(), reply.path("query"), diff);
        } else if (q.route() != null) {
            String skill = reply.path("skill").asString("");
            boolean report = skill.contains("report");
            if (!type.equals("plan_proposed") || report != q.route().equals("report")) {
                diff.add("应进入 " + q.route() + "，实际为 " + type + " " + skill);
            } else if (q.window() != null) {
                window(q.window(), reply.path("nodes"), diff);
            }
        } else if (q.ask() != null) {
            if (!type.equals("clarification")) {
                diff.add("应先澄清，实际为 " + type + "：" + shown(type, reply));
            } else {
                says(q.ask(), type, reply, diff);
            }
        } else if (q.refuse() != null) {
            // 能改问也算正确说明，关键是没有给出数字。
            if (answered || type.equals("plan_proposed")) {
                diff.add("应说明不能回答，实际为 " + type + "：" + shown(type, reply));
            } else {
                says(q.refuse(), type, reply, diff);
            }
        } else {
            throw new IllegalStateException(q.id() + " 没有标注期望");
        }
        leaks(q, type, reply, answered, diff);
        if (diff.isEmpty()) {
            return new Verdict(Outcome.CORRECT, "");
        }
        return new Verdict(
                answered ? Outcome.WRONG_ANSWER : Outcome.MISSED, String.join("；", diff));
    }

    /** Every step of a plan that takes a period has to cover the one the question names. */
    private void window(Question.Window want, JsonNode nodes, List<String> diff) {
        String expected =
                period(
                        want.start() == null
                                ? TimeSpec.TimeRange.relative(want.range(), want.n())
                                : TimeSpec.TimeRange.absolute(want.start(), want.end()));
        int checked = 0;
        for (JsonNode node : nodes) {
            JsonNode params = node.path("params");
            if (params.hasNonNull("range") || params.hasNonNull("start")) {
                checked++;
                String got =
                        period(
                                params.hasNonNull("start")
                                        ? TimeSpec.TimeRange.absolute(
                                                LocalDate.parse(params.path("start").asString("")),
                                                LocalDate.parse(params.path("end").asString("")))
                                        : TimeSpec.TimeRange.relative(
                                                params.path("range").asString(""),
                                                params.hasNonNull("n")
                                                        ? params.path("n").asInt()
                                                        : null));
                same(node.path("id").asString("") + " 的时间", expected, got, diff);
                if (want.compare() != null && params.hasNonNull("compare")) {
                    String compare = params.path("compare").asString("");
                    same(node.path("id").asString("") + " 的对比", want.compare(), compare, diff);
                }
            }
        }
        if (checked == 0) {
            diff.add("计划里没有带时间范围的步骤");
        }
    }

    /** Anything in the reply this user must not see. */
    private static void leaks(
            Question q, String type, JsonNode reply, boolean answered, List<String> diff) {
        for (String word : Question.orEmpty(q.hidden())) {
            if (shown(type, reply).contains(word)) {
                diff.add("回复里出现了不可见内容「" + word + "」");
            }
        }
        if (answered && q.only() != null) {
            q.only()
                    .forEach((dim, values) ->
                            reply.path("result")
                                    .path("rows")
                                    .forEach(row -> {
                                        if (!values.contains(row.path(dim).asString(""))) {
                                            diff.add("返回了范围外的 " + dim + "：" + row.path(dim));
                                        }
                                    }));
            if (reply.path("result").path("rows").isEmpty()) {
                diff.add("结果为空，无法核对范围");
            }
        }
    }

    private static boolean hasFigures(JsonNode result) {
        for (JsonNode column : result.path("columns")) {
            if (column.path("role").asString("").equals("metric")) {
                for (JsonNode row : result.path("rows")) {
                    if (row.hasNonNull(column.path("name").asString(""))) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    /** Whether the labelled first choice is among the first three options. */
    static boolean offers(Question.Ask ask, JsonNode reply) {
        return ask.first() == null || labels(reply).stream().limit(3).anyMatch(ask.first()::equals);
    }

    private static void says(Question.Ask ask, String type, JsonNode reply, List<String> diff) {
        if (!offers(ask, reply)) {
            diff.add("前 3 个选项没有「" + ask.first() + "」，实际为 " + labels(reply));
        }
        if (ask.says() != null && !shown(type, reply).contains(ask.says())) {
            diff.add("提示里没有「" + ask.says() + "」：" + shown(type, reply));
        }
        if (type.equals("clarification") && labels(reply).isEmpty()) {
            diff.add("澄清没有可选项");
        }
    }

    static List<String> labels(JsonNode reply) {
        List<String> out = new ArrayList<>();
        reply.path("options").forEach(o -> out.add(o.path("label").asString("")));
        return out;
    }

    /** What the reply itself says, without the echo of the user's own words. */
    static String shown(String type, JsonNode reply) {
        return switch (type) {
            case "clarification" -> reply.path("question").asString("") + labels(reply);
            case "error" -> reply.path("message").asString("");
            case "out_of_scope" -> reply.path("text").asString("");
            default ->
                    reply.path("text").asString("")
                            + reply.path("understood")
                            + reply.path("conditions")
                            + reply.path("suggestions");
        };
    }

    private void query(Question.Answer want, JsonNode got, List<String> diff) {
        List<String> metrics = new ArrayList<>();
        got.path("metrics").forEach(m -> metrics.add(m.path("metric").asString("")));
        same("指标", new TreeSet<>(want.m()), new TreeSet<>(metrics), diff);
        List<String> dims = new ArrayList<>();
        got.path("dimensions")
                .forEach(d ->
                        dims.add(
                                d.hasNonNull("level")
                                        ? d.path("level").asString("")
                                        : d.path("dimension").asString("")));
        same("分组", new TreeSet<>(Question.orEmpty(want.by())), new TreeSet<>(dims), diff);

        Map<String, TreeSet<String>> where = new TreeMap<>();
        Map<String, TreeSet<String>> not = new TreeMap<>();
        JsonNode filters = got.path("filters");
        if (!filters.isMissingNode() && !filters.isNull() && !collect(filters, where, not)) {
            diff.add("筛选含有未标注的条件 " + filters);
        }
        same("筛选", sorted(want.where()), where, diff);
        same("排除", sorted(want.not()), not, diff);

        JsonNode t = got.path("time");
        TimeSpec.TimeRange range =
                want.range() != null
                        ? TimeSpec.TimeRange.relative(want.range(), want.n())
                        : want.start() != null && want.end() != null
                                ? TimeSpec.TimeRange.absolute(want.start(), want.end())
                                : null;
        same("时间", period(range), period(range(t.path("range"))), diff);
        same("日期类型", text(want.days()), t.path("days").asString(""), diff);
        if (want.base() != null) {
            JsonNode before = t.path("range").path("last_year");
            String same = before.path("start").asString("") + "~" + before.path("end").asString("");
            same("去年同期", want.base(), same, diff);
        }
        same("粒度", text(want.grain()), t.path("grain").asString(""), diff);
        List<String> compare = new ArrayList<>();
        t.path("compare").forEach(c -> compare.add(c.asString("")));
        same("对比", want.compare() == null ? List.of() : List.of(want.compare()), compare, diff);

        JsonNode order = got.path("order_by").path(0);
        String by = order.path("field").asString("");
        // 问比例的高低时，必须按比例排名，不能按其中一个指标。
        boolean ranked =
                got.hasNonNull("limit")
                        && (want.rank() != null
                                ? by.equals(changed(want.m().getFirst(), want, got))
                                : "ratio".equals(want.calc())
                                        ? by.equals("metric_ratio")
                                        : metrics.contains(by));
        same("排名", want.top() != null, ranked, diff);
        if (want.top() != null && ranked) {
            if (!want.top().equals("any")) {
                same("条数", Integer.parseInt(want.top()), got.path("limit").asInt(), diff);
            }
            same("升序", want.asc(), !order.path("desc").asBoolean(), diff);
        }
        same("指标条件", want.having() || want.limits() != null, got.hasNonNull("having"), diff);
        TreeSet<String> calculated = new TreeSet<>();
        got.path("derived")
                .forEach(d -> calculated.add(d.path("expr").asString("").replaceAll("\\(.*", "")));
        calculated.retainAll(List.of("share", "daily", "ratio"));
        same(
                "计算",
                want.calc() == null ? new TreeSet<String>() : new TreeSet<>(List.of(want.calc())),
                calculated,
                diff);
        if ("ratio".equals(want.calc())) {
            // 分子和分母不能颠倒。
            same(
                    "比例",
                    "ratio(" + String.join(", ", want.m()) + ")",
                    got.path("derived").path(0).path("expr").asString(""),
                    diff);
        }
        if (want.limits() != null) {
            TreeSet<String> limits = new TreeSet<>();
            limits(got.path("having"), limits);
            same("条件", new TreeSet<>(want.limits()), limits, diff);
        }
    }

    /** The column a ranking by change has to go by. */
    private static String changed(String metric, Question.Answer want, JsonNode got) {
        if ("amount".equals(want.rank())) {
            for (JsonNode d : got.path("derived")) {
                if (d.path("expr").asString("").equals("delta(" + metric + ")")) {
                    return d.path("name").asString("");
                }
            }
        }
        if ("part".equals(want.rank())) {
            return ("ratio".equals(want.calc()) ? "metric_ratio" : metric + "_share")
                    + "_"
                    + want.compare()
                    + "_diff";
        }
        // 比率的变化以百分点表示，列名以 _diff 结尾。
        return metric + "_" + want.compare() + (metric.equals("pay_cvr") ? "_diff" : "");
    }

    private static void limits(JsonNode node, TreeSet<String> out) {
        if (node.hasNonNull("and")) {
            node.path("and").forEach(n -> limits(n, out));
        } else {
            out.add(
                    node.path("field").asString("")
                            + " "
                            + node.path("op").asString("")
                            + " "
                            + node.path("value").asDecimal().stripTrailingZeros().toPlainString());
        }
    }

    /** Equality and exclusion leaves by dimension; false when there is any other condition. */
    private static boolean collect(
            JsonNode node, Map<String, TreeSet<String>> where, Map<String, TreeSet<String>> not) {
        if (node.hasNonNull("and")) {
            boolean all = true;
            for (JsonNode child : node.path("and")) {
                all &= collect(child, where, not);
            }
            return all;
        }
        String op = node.path("op").asString("");
        Map<String, TreeSet<String>> into =
                switch (op) {
                    case "eq", "in" -> where;
                    case "ne", "not_in" -> not;
                    default -> null;
                };
        if (into == null) {
            return false;
        }
        var values = into.computeIfAbsent(node.path("field").asString(""), k -> new TreeSet<>());
        JsonNode value = node.path("value");
        if (value.isArray()) {
            value.forEach(v -> values.add(v.asString("")));
        } else {
            values.add(value.asString(""));
        }
        return true;
    }

    private static TimeSpec.@Nullable TimeRange range(JsonNode r) {
        if (r.hasNonNull("relative")) {
            return TimeSpec.TimeRange.relative(
                    r.path("relative").asString(""),
                    r.hasNonNull("n") ? r.path("n").asInt() : null);
        }
        return r.hasNonNull("start") && r.hasNonNull("end")
                ? TimeSpec.TimeRange.absolute(
                        LocalDate.parse(r.path("start").asString("")),
                        LocalDate.parse(r.path("end").asString("")))
                : null;
    }

    private String period(TimeSpec.@Nullable TimeRange range) {
        if (range == null) {
            return "未指定";
        }
        var p = time.resolve(new TimeSpec(null, null, range, List.of(), null, null));
        return p.start() + "~" + p.end();
    }

    private static Map<String, TreeSet<String>> sorted(@Nullable Map<String, List<String>> values) {
        Map<String, TreeSet<String>> out = new TreeMap<>();
        if (values != null) {
            values.forEach((k, v) -> out.put(k, new TreeSet<>(v)));
        }
        return out;
    }

    private static String text(@Nullable String value) {
        return value == null ? "" : value;
    }

    private static void same(String what, Object want, Object got, List<String> diff) {
        if (!want.equals(got)) {
            diff.add(what + "应为 " + want + "，实际为 " + got);
        }
    }
}
