package io.staffos.app.web;

import io.staffos.app.intelligence.McpTools;
import io.staffos.common.BiException;
import io.staffos.governance.audit.Audited;
import io.staffos.governance.security.CurrentScope;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** 无状态 Streamable HTTP。只返回 JSON，不保留客户端会话或建立服务端推送流。 */
@RestController
@RequestMapping("/api/v1/mcp")
public class McpController {
    private static final String VERSION = "2025-06-18";
    private final McpTools tools;
    private final JsonMapper json;
    private final List<String> origins;

    public McpController(
            McpTools tools, JsonMapper json, @Value("${BI_MCP_ORIGINS:}") String allowed) {
        this.tools = tools;
        this.json = json;
        origins =
                Arrays.stream(allowed.split(","))
                        .map(String::strip)
                        .filter(v -> !v.isEmpty())
                        .toList();
    }

    @GetMapping
    public ResponseEntity<Void> mcpStream(
            @RequestHeader(value = "Origin", required = false) @Nullable String origin) {
        return ResponseEntity.status(origin != null && !origins.contains(origin) ? 403 : 405)
                .build();
    }

    @PostMapping(consumes = "application/json", produces = "application/json")
    @Audited("mcp.request")
    public ResponseEntity<?> mcpRpc(
            @RequestBody String body,
            @RequestHeader(value = "Origin", required = false) @Nullable String origin,
            @RequestHeader(value = "MCP-Protocol-Version", required = false)
                    @Nullable String protocol) {
        if (origin != null && !origins.contains(origin)) {
            return ResponseEntity.status(403).build();
        }
        if (protocol != null && !VERSION.equals(protocol)) {
            return ResponseEntity.badRequest().build();
        }
        if (body.length() > 65536) {
            return ResponseEntity.status(413).build();
        }
        JsonNode request;
        try {
            request = json.readTree(body);
        } catch (tools.jackson.core.JacksonException e) {
            return error(null, -32700, "JSON 格式有误");
        }
        var id = request.get("id");
        String method = request.path("method").asString("");
        if (!"2.0".equals(request.path("jsonrpc").asString(""))
                || method.isBlank()
                || id != null && !id.isString() && !id.isIntegralNumber()) {
            return error(null, -32600, "无效的 JSON-RPC 请求");
        }
        if (id == null) {
            return ResponseEntity.accepted().build();
        }
        var params = request.path("params");
        Object result;
        try {
            result =
                    switch (method) {
                        case "initialize" ->
                                Map.of(
                                        "protocolVersion",
                                        VERSION,
                                        "capabilities",
                                        Map.of("tools", Map.of("listChanged", false)),
                                        "serverInfo",
                                        Map.of("name", "agentic-bi", "version", "1.0.0"));
                        case "ping" -> Map.of();
                        case "tools/list" -> Map.of("tools", tools.list());
                        case "tools/call" -> invoke(params);
                        default -> null;
                    };
        } catch (IllegalArgumentException ex) {
            return error(id, -32602, "工具名称或参数不正确");
        }
        if (result == null) {
            return error(id, -32601, "未知方法");
        }
        return ResponseEntity.ok(Map.of("jsonrpc", "2.0", "id", id, "result", result));
    }

    private Object invoke(JsonNode params) {
        String name = params.path("name").asString("");
        try {
            Object result =
                    tools.call(
                            name,
                            params.has("arguments")
                                    ? params.get("arguments")
                                    : json.createObjectNode(),
                            CurrentScope.get());
            return Map.of(
                    "content",
                    List.of(Map.of("type", "text", "text", json.writeValueAsString(result))),
                    "structuredContent",
                    result,
                    "isError",
                    false);
        } catch (BiException ex) {
            return Map.of(
                    "content",
                    List.of(
                            Map.of(
                                    "type",
                                    "text",
                                    "text",
                                    ex.code().name() + "：请检查指标、权限、数据范围或服务状态")),
                    "isError",
                    true);
        }
    }

    private static ResponseEntity<?> error(@Nullable JsonNode id, int code, String message) {
        Map<String, Object> response = new LinkedHashMap<>();
        response.put("jsonrpc", "2.0");
        response.put("id", id);
        response.put("error", Map.of("code", code, "message", message));
        return ResponseEntity.ok(response);
    }
}
