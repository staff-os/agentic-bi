package io.staffos.app.web;

import io.staffos.agent.event.EventType;
import io.staffos.agent.event.SessionEvent;
import io.staffos.agent.event.SessionEventStore;
import io.staffos.app.intelligence.AnswerEvidence;
import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.common.Scope;
import io.staffos.query.acl.ExportGuard;
import io.staffos.query.acl.PermissionEngine;
import io.staffos.semantic.service.SemanticRepository;
import java.time.Clock;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Report files of a conversation. A report keeps the numbers of the day it was written, so the file
 * is only given out while its reader's data permissions are still the ones it was written under.
 */
@Component
public class SessionReports {
    private final SessionEventStore events;
    private final AnswerEvidence evidence;
    private final SemanticRepository semantics;
    private final PermissionEngine permissions;
    private final JsonMapper json;
    private final ZoneId zone;
    private final ExportGuard exports;
    private final Clock clock;

    public SessionReports(
            SessionEventStore events,
            SemanticRepository semantics,
            PermissionEngine permissions,
            JsonMapper json,
            ExportGuard exports,
            Clock clock,
            ZoneId zone,
            AnswerEvidence evidence) {
        this.evidence = evidence;
        this.exports = exports;
        this.clock = clock;
        this.events = events;
        this.semantics = semantics;
        this.permissions = permissions;
        this.json = json;
        this.zone = zone;
    }

    /**
     * A file to download.
     *
     * @param name file name
     * @param text its content
     */
    record ReportFile(String name, String text) {}

    /** The report written as event {@code seq} of a session the caller owns. */
    ReportFile markdown(String sessionId, long seq, Scope scope) {
        List<SessionEvent> log = events.after(sessionId, 0);
        SessionEvent report =
                log.stream()
                        .filter(e -> e.seq() == seq && EventType.REPORT.equals(e.type()))
                        .findFirst()
                        .orElseThrow(() -> new BiException(ErrorCode.NOT_FOUND, "没有找到这份报告"));
        JsonNode payload = json.valueToTree(report.payload());
        exports.require(scope);
        requireSameAccess(payload, scope);
        requireExportable(payload, scope);
        String planId = payload.path("planId").asString("");
        List<SessionEvent> run =
                log.stream().filter(e -> planId.equals(e.payload().get("planId"))).toList();
        JsonNode review =
                run.stream()
                        .filter(e -> EventType.REVIEW.equals(e.type()) && e.seq() > seq)
                        .findFirst()
                        .map(e -> json.<JsonNode>valueToTree(e.payload()).path("review"))
                        .orElseGet(json::missingNode);
        String text =
                ReportMarkdown.write(
                        new ReportMarkdown.Source(
                                question(log, run),
                                report.at(),
                                scope.userId(),
                                clock.instant(),
                                payload,
                                review,
                                steps(run)),
                        zone,
                        scope.hasRole(Access.SQL_EXPLORER));
        String title = payload.path("report").path("title").asString("").strip();
        String name =
                (title.isEmpty() ? "分析报告" : title).replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]", "_");
        return new ReportFile(name + ".md", text);
    }

    private void requireSameAccess(JsonNode payload, Scope scope) {
        boolean same =
                scope.permissionFingerprint().equals(payload.path("accessVersion").asString(""));
        String now = permissions.fingerprint(semantics.current(scope), scope);
        for (JsonNode step : payload.path("stepLineages")) {
            same &= now.equals(step.path("lineage").path("aclFingerprint").asString(""));
        }
        if (!same || !evidence.safe(payload, scope)) {
            throw new BiException(ErrorCode.PERMISSION_DENIED, "数据权限在报告生成后有调整，请重新分析后再下载");
        }
    }

    /** 报告里每一步用到的字段都须允许导出。 */
    private void requireExportable(JsonNode payload, Scope scope) {
        List<ExportGuard.Used> fields = new ArrayList<>();
        List<String> untraced = new ArrayList<>();
        for (JsonNode step : payload.path("stepLineages")) {
            JsonNode lineage = step.path("lineage");
            if (lineage.path("fields").isEmpty()) {
                lineage.path("datasets").forEach(d -> untraced.add(d.asString("")));
            }
            for (JsonNode f : lineage.path("fields")) {
                if (ExportGuard.Used.shown(
                        f.path("role").asString(""), f.path("masked").asBoolean())) {
                    fields.add(
                            new ExportGuard.Used(
                                    f.path("dataset").asString(""),
                                    f.path("fieldKey").asString("")));
                }
            }
        }
        exports.check(fields, untraced, false, scope);
    }

    /** What the user asked: the last message before the plan was proposed. */
    private static String question(List<SessionEvent> log, List<SessionEvent> run) {
        long proposed = run.getFirst().seq();
        return log.stream()
                .filter(e -> EventType.USER_MESSAGE.equals(e.type()) && e.seq() < proposed)
                .reduce((a, b) -> b)
                .map(e -> String.valueOf(e.payload().getOrDefault("text", "")))
                .orElse("");
    }

    private static List<ReportMarkdown.Step> steps(List<SessionEvent> run) {
        Map<String, ReportMarkdown.Step> steps = new LinkedHashMap<>();
        for (SessionEvent e : run) {
            String node = String.valueOf(e.payload().get("node"));
            String title = String.valueOf(e.payload().getOrDefault("title", node));
            if (EventType.NODE_STARTED.equals(e.type())) {
                steps.put(node, new ReportMarkdown.Step(title, null));
            } else if (EventType.NODE_DONE.equals(e.type())) {
                steps.put(
                        node,
                        new ReportMarkdown.Step(
                                title, String.valueOf(e.payload().getOrDefault("summary", ""))));
            }
        }
        return List.copyOf(steps.values());
    }
}
