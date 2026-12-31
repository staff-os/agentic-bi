package io.staffos.governance.limits;

/** 只按 Spring 匹配的固定路由模板分组。未知接口、导出、文件解析与其他操作仍用通用额度。 */
public enum RequestGroup {
    GENERAL("操作"),
    QUESTION("提问"),
    WORKSPACE("工作台信息读取"),
    HISTORY("会话历史读取"),
    STREAM("会话连接"),
    RECEIPT("页面回执");

    private final String label;

    RequestGroup(String label) {
        this.label = label;
    }

    String label() {
        return label;
    }

    static RequestGroup of(String method, String route) {
        if ("POST".equals(method)) {
            return switch (route) {
                case "/api/v1/sessions/{id}/messages", "/api/v1/sessions/{id}/business-actions" ->
                        QUESTION;
                case "/api/v1/diagnostics/operations/{id}/receipt" -> RECEIPT;
                default -> GENERAL;
            };
        }
        if (!"GET".equals(method) && !"HEAD".equals(method)) {
            return GENERAL;
        }
        return switch (route) {
            case "/api/v1/sessions/{id}/history" -> HISTORY;
            case "/api/v1/sessions/{id}/events" -> STREAM;
            case "/api/v1/auth/me",
                    "/api/v1/models/options",
                    "/api/v1/analysis/fields",
                    "/api/v1/questions/saved",
                    "/api/v1/goals/capabilities",
                    "/api/v1/dashboards/capabilities",
                    "/api/v1/monitor/capabilities",
                    "/api/v1/permissions/capabilities",
                    "/api/v1/accounts/capabilities",
                    "/api/v1/inbox/unread",
                    "/api/v1/sessions",
                    "/api/v1/sessions/search",
                    "/api/v1/question-files",
                    "/api/v1/question-files/{key}" ->
                    WORKSPACE;
            default -> GENERAL;
        };
    }
}
