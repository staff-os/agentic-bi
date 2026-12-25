package io.staffos.agent.tool;

import io.staffos.review.AnalysisReport;
import io.staffos.review.Cause;
import io.staffos.review.Claim;
import io.staffos.review.Evidence;
import io.staffos.review.Figure;
import io.staffos.skill.BuiltinTools;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * Writes the report from earlier steps' outputs. Every number in a fact cites its evidence cell, so
 * the reviewer can check it without knowing how the analysis ran. An event becomes the "main cause"
 * only when its whole scope matches where the change was found; otherwise it is a "possible cause".
 */
public final class WriteReportTool implements AnalysisTool {

    @Override
    public String name() {
        return BuiltinTools.WRITE_REPORT;
    }

    @Override
    public ToolOutput run(ToolCall call) {
        String kind = call.param("kind", "attribution");
        List<Claim> claims = new ArrayList<>();
        List<Evidence> evidence = new ArrayList<>();
        Drills drills = new Drills();
        String headline = null;
        String primary = call.required("metric");
        boolean significant = false;
        double change = 0;
        Map<String, Object> eventsData = null;
        String eventsId = null;
        String composition = "";
        String path = "";
        for (Map.Entry<String, ToolOutput> e : call.upstream().entrySet()) {
            ToolOutput out = e.getValue();
            if (out.evidence() != null) {
                evidence.add(out.evidence());
            }
            Map<String, Object> d = out.data();
            if (d.containsKey("significant")) {
                claims.add(changeClaim(e.getKey(), out));
                if (primary.equals(d.get("metric"))) {
                    significant = Boolean.TRUE.equals(d.get("significant"));
                    change = ((Number) d.get("change")).doubleValue();
                    headline = out.summary();
                }
            } else if (d.containsKey("dimension") && d.get("top") != null) {
                claims.add(drillClaim(e.getKey(), out));
                drills.add(e.getKey(), d);
            } else if (d.get("parts") instanceof List<?> parts) {
                claims.add(partsClaim(e.getKey(), out, parts));
                composition = composition(d.get("drivers"));
            } else if (d.get("layers") instanceof List<?> layers) {
                claims.add(pathClaim(e.getKey(), out));
                path = drills.locate(d, layers);
            } else if (d.containsKey("events")) {
                eventsData = d;
                eventsId = e.getKey();
            }
        }
        String conclusion = opening(headline, significant ? composition + path : "");
        // 无人查看过程的告警分析只陈述同期事件，不判断它是否为原因。
        boolean alert = "alert".equals(kind);
        if (significant && path.isEmpty() && (alert || eventsId == null)) {
            conclusion += concentrated(drills.tops);
        }
        List<Cause> causes = new ArrayList<>();
        if (eventsId != null && significant) {
            drills.fixed.putAll(ToolCall.fixed(call.filters()));
            Map<?, ?> main = alert ? null : mainCause(eventsData, drills, change);
            Claim cause;
            if (main != null) {
                cause = mainClaim(eventsId, main, drills);
                causes.add(
                        new Cause(
                                claims.size(), primary, eventsId, String.valueOf(main.get("id"))));
            } else {
                cause = unconfirmed(alert, eventsId, eventsData, drills, change);
            }
            claims.add(cause);
            conclusion += cause.text();
        }
        String title = "weekly".equals(kind) ? call.param("title", "经营周报") : "异动归因报告";
        AnalysisReport report = new AnalysisReport(title, conclusion, claims, evidence);
        return new ToolOutput(
                conclusion, null, Map.of("report", report, ToolOutput.CAUSES, causes), false);
    }

    private static String opening(@Nullable String headline, String located) {
        return (headline == null ? "" : headline + "。") + located;
    }

    /** 没有能确认的主要原因时，只写同期事件或可能原因。 */
    private static Claim unconfirmed(
            boolean alert,
            String eventsId,
            Map<String, Object> eventsData,
            Drills drills,
            double change) {
        return alert
                ? coincidence(eventsId, eventsData, change)
                : possibleClaim(eventsId, eventsData, drills, change);
    }

    /** What the drill-downs found, by dimension. */
    private static final class Drills {
        private final List<String> ids = new ArrayList<>();
        private final List<String> tops = new ArrayList<>();
        private final Map<String, String> topByDimension = new java.util.LinkedHashMap<>();

        /** 逐层定位到的取值，按维度。 */
        private final Map<String, String> path = new java.util.LinkedHashMap<>();

        /** 问题已限定的取值，按维度。 */
        private final Map<String, List<String>> fixed = new java.util.LinkedHashMap<>();

        /** 每个维度的首位取值都与总变化同向。 */
        private boolean aligned = true;

        void add(String nodeId, Map<String, Object> d) {
            if (d.get("topContribution") instanceof Number share && share.doubleValue() <= 0) {
                aligned = false;
            }
            String top = String.valueOf(d.get("top"));
            ids.add(nodeId);
            tops.add(top);
            if (!Boolean.TRUE.equals(d.get("masked"))) {
                topByDimension.putIfAbsent(String.valueOf(d.get("dimension")), top);
            }
        }

        /** 记下逐层定位到的取值，返回写进结论的话。 */
        private String locate(Map<String, Object> d, List<?> layers) {
            if (d.get("located") instanceof Map<?, ?> found) {
                found.forEach((dim, value) -> path.put(String.valueOf(dim), String.valueOf(value)));
            }
            return String.format(
                    "逐层定位到「%s」，占全部变化的 %.1f%%。",
                    String.join("」→「", layers.stream().map(String::valueOf).toList()),
                    (double) d.get("overall") * 100);
        }

        /** 变化出现在这个维度的哪个取值。逐层定位比单个维度的首位取值更细，以它为准。 */
        private @Nullable String found(String dimension) {
            return path.getOrDefault(dimension, topByDimension.get(dimension));
        }

        private boolean knows(String dimension) {
            return found(dimension) != null || fixed.containsKey(dimension);
        }
    }

    private static Claim changeClaim(String nodeId, ToolOutput out) {
        Map<String, Object> d = out.data();
        String metric = String.valueOf(d.get("metric"));
        Map<String, Object> row = Map.of("metric", metric);
        if (Boolean.TRUE.equals(d.get("empty"))) {
            return new Claim(out.summary(), Claim.Kind.FACT, List.of(), List.of(nodeId));
        }
        Figure current = new Figure("本期", (double) d.get("current"), nodeId, row, "current");
        if (Boolean.FALSE.equals(d.get("comparable"))) {
            return new Claim(out.summary(), Claim.Kind.FACT, List.of(current), List.of());
        }
        List<Figure> figures =
                List.of(
                        current,
                        new Figure("对比期", (double) d.get("previous"), nodeId, row, "previous"),
                        new Figure("变化", (double) d.get("change"), nodeId, row, "change"));
        return new Claim(out.summary(), Claim.Kind.FACT, figures, List.of());
    }

    private static Claim drillClaim(String nodeId, ToolOutput out) {
        Map<String, Object> d = out.data();
        Map<String, Object> row =
                Map.of(String.valueOf(d.get("column")), String.valueOf(d.get("top")));
        List<Figure> figures = new ArrayList<>();
        figures.add(new Figure("变化量", (double) d.get("topDelta"), nodeId, row, "delta"));
        if (d.get("topContribution") instanceof Double c) {
            figures.add(new Figure("贡献度", c, nodeId, row, "contribution"));
        }
        return new Claim(out.summary(), Claim.Kind.FACT, figures, List.of());
    }

    private static Claim pathClaim(String nodeId, ToolOutput out) {
        List<Figure> figures = new ArrayList<>();
        Evidence layers = out.evidence();
        if (layers != null) {
            for (Map<String, Object> layer : layers.rows()) {
                Map<String, Object> row = Map.of("layer", String.valueOf(layer.get("layer")));
                String name = String.valueOf(layer.get("value"));
                figures.add(
                        new Figure(
                                name + " 变化量", (double) layer.get("delta"), nodeId, row, "delta"));
                figures.add(
                        new Figure(
                                name + " 贡献度",
                                (double) layer.get("contribution"),
                                nodeId,
                                row,
                                "contribution"));
                figures.add(
                        new Figure(
                                name + " 占全部变化",
                                (double) layer.get("overall"),
                                nodeId,
                                row,
                                "overall"));
            }
        }
        return new Claim(out.summary(), Claim.Kind.FACT, figures, List.of());
    }

    private static Claim partsClaim(String nodeId, ToolOutput out, List<?> parts) {
        List<Figure> figures = new ArrayList<>();
        for (Object o : parts) {
            if (!(o instanceof Map<?, ?> p)) {
                continue;
            }
            String name = String.valueOf(p.get("part"));
            Map<String, Object> row = Map.of("part", name);
            for (var column :
                    Map.of("current", "本期", "previous", "对比期", "change", "变化").entrySet()) {
                if (p.get(column.getKey()) instanceof Double v) {
                    figures.add(
                            new Figure(
                                    name + " " + column.getValue(),
                                    v,
                                    nodeId,
                                    row,
                                    column.getKey()));
                }
            }
        }
        return new Claim(out.summary(), Claim.Kind.FACT, figures, List.of());
    }

    /** 构成变化是算术结果，用词与业务原因分开。 */
    private static String composition(@Nullable Object drivers) {
        if (!(drivers instanceof List<?> names) || names.isEmpty()) {
            return "";
        }
        String joined = String.join("」「", names.stream().map(String::valueOf).toList());
        return names.size() == 1
                ? "按算式拆开看，变化主要来自「" + joined + "」。"
                : "按算式拆开看，「" + joined + "」都有影响。";
    }

    private static String concentrated(List<String> tops) {
        return tops.isEmpty() ? "" : "变化集中在「" + String.join("」「", tops) + "」。";
    }

    private static List<Map<?, ?>> events(Map<String, Object> data) {
        List<Map<?, ?>> events = new ArrayList<>();
        if (data.get("events") instanceof List<?> raw) {
            for (Object o : raw) {
                if (o instanceof Map<?, ?> m) {
                    events.add(m);
                }
            }
        }
        return events;
    }

    /** 告警里的事件：最多列三项，一律写成待核实。故障不能解释上涨，不列出。 */
    private static Claim coincidence(String eventsId, Map<String, Object> data, double change) {
        List<String> names =
                events(data).stream()
                        .filter(ev -> change < 0 || !"incident".equals(ev.get("type")))
                        .limit(3)
                        .map(ev ->
                                String.format(
                                        "「%s」（%s ~ %s，来源：%s）",
                                        ev.get("name"),
                                        ev.get("start"),
                                        ev.get("end"),
                                        ev.get("source")))
                        .toList();
        String text =
                names.isEmpty() ? "没有找到同期的业务事件。" : "同期发生，待核实：" + String.join("、", names) + "。";
        return new Claim(text, Claim.Kind.INFERENCE, List.of(), List.of(eventsId));
    }

    /** 能解释这次变化的事件：事件范围的每个维度都已定位或由问题限定，并且取值吻合。没有拆解过的维度无法核对，不能写成主要原因。 */
    private static @Nullable Map<?, ?> mainCause(
            Map<String, Object> eventsData, Drills drills, double change) {
        // 故障仅能解释下降。相反方向的变化不因渠道相同就判为主因。
        if (change >= 0 || !drills.aligned) {
            return null;
        }
        return events(eventsData).stream()
                .filter(ev -> !ev.containsKey("via") && "incident".equals(ev.get("type")))
                .filter(ev ->
                        !matched(ev, drills).isEmpty()
                                && ((Map<?, ?>) ev.get("scope"))
                                        .entrySet().stream().allMatch(s -> within(s, drills)))
                .findFirst()
                .orElse(null);
    }

    /** 事件范围包含的定位结果，不含问题自己限定的取值。 */
    private static List<String> matched(Map<?, ?> event, Drills drills) {
        List<String> out = new ArrayList<>();
        if (event.get("scope") instanceof Map<?, ?> scope) {
            scope.forEach((dimension, values) -> {
                String found = drills.found(String.valueOf(dimension));
                if (found != null && values instanceof List<?> l && l.contains(found)) {
                    out.add(found);
                }
            });
        }
        return out;
    }

    private static boolean within(Map.Entry<?, ?> scoped, Drills drills) {
        if (!(scoped.getValue() instanceof List<?> values)) {
            return false;
        }
        String dimension = String.valueOf(scoped.getKey());
        String found = drills.found(dimension);
        return found != null
                ? values.contains(found)
                : drills.fixed.getOrDefault(dimension, List.of()).stream()
                        .anyMatch(values::contains);
    }

    /** 已知的维度都吻合，只是还有维度没有拆解过。 */
    private static boolean unchecked(Map<?, ?> event, Drills drills) {
        return event.get("scope") instanceof Map<?, ?> scope
                && !scope.keySet().stream().allMatch(d -> drills.knows(String.valueOf(d)))
                && scope.entrySet().stream()
                        .filter(s -> drills.knows(String.valueOf(s.getKey())))
                        .allMatch(s -> within(s, drills));
    }

    private static List<String> cites(String eventsId, Drills drills) {
        List<String> cites = new ArrayList<>(drills.ids);
        cites.add(eventsId);
        return cites;
    }

    private static Claim mainClaim(String eventsId, Map<?, ?> ev, Drills drills) {
        return new Claim(
                String.format(
                        "主要原因：%s（%s ~ %s，来源：%s），与下钻定位的「%s」吻合。",
                        ev.get("name"),
                        ev.get("start"),
                        ev.get("end"),
                        ev.get("source"),
                        String.join("」「", matched(ev, drills))),
                Claim.Kind.INFERENCE,
                List.of(),
                cites(eventsId, drills));
    }

    private static Claim possibleClaim(
            String eventsId, Map<String, Object> eventsData, Drills drills, double change) {
        List<Map<?, ?>> events = events(eventsData);
        List<String> cites = cites(eventsId, drills);
        events.removeIf(ev -> "incident".equals(ev.get("type")) && change >= 0);
        if (!events.isEmpty()) {
            Map<?, ?> ev = events.get(0);
            if (ev.get("via") instanceof List<?> inputs) {
                String names = String.join("」「", inputs.stream().map(String::valueOf).toList());
                return new Claim(
                        String.format(
                                "待验证线索：同期有「%s」，它涉及组成指标「%s」，现有数据不能说明它就是原因。", ev.get("name"), names),
                        Claim.Kind.INFERENCE,
                        List.of(),
                        cites);
            }
            return new Claim(
                    String.format(
                            "可能原因：同期有「%s」，但%s，需要进一步核实。",
                            ev.get("name"),
                            unchecked(ev, drills) ? "还没有按它涉及的全部维度拆解" : "其范围与下钻结果不完全吻合"),
                    Claim.Kind.INFERENCE,
                    List.of(),
                    cites);
        }
        if (drills.tops.isEmpty()) {
            return new Claim("未召回到同期业务事件，暂无足够证据判断原因。", Claim.Kind.INFERENCE, List.of(), cites);
        }
        return new Claim(
                "未召回到同期业务事件，建议结合「" + String.join("」「", drills.tops) + "」的业务情况进一步排查。",
                Claim.Kind.INFERENCE,
                List.of(),
                cites);
    }
}
