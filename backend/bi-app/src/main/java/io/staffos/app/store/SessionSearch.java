package io.staffos.app.store;

import io.staffos.agent.Session;
import io.staffos.agent.event.EventType;
import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.common.Scope;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/** Finds the caller's own conversations by title or by what was asked in them. */
@Component
public class SessionSearch {
    /** Most conversations one search returns. */
    public static final int MAX_HITS = 50;

    /** Longest text that can be searched for. */
    public static final int MAX_LENGTH = 100;

    private static final String COLUMNS =
            "s.id, s.tenant, s.owner, s.title, s.created_at, s.pinned FROM chat_session s";
    private static final String ORDER = " ORDER BY s.pinned DESC, s.created_at DESC, s.id";

    private final JdbcClient jdbc;
    private final JsonMapper json;

    public SessionSearch(JdbcClient jdbc, JsonMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    /**
     * A conversation that matches.
     *
     * @param session the conversation
     * @param question the latest question in it that contains the text; null when only the title does
     */
    public record SessionHit(Session session, @Nullable String question) {}

    private record Asked(Session session, String question) {}

    /** The caller's conversations containing the text, in the order the history lists them. */
    public List<SessionHit> search(Scope scope, String query) {
        String text = query.strip();
        if (text.isEmpty()) {
            throw new BiException(ErrorCode.INVALID_QUERY, "请输入要搜索的内容");
        }
        if (text.length() > MAX_LENGTH) {
            throw new BiException(ErrorCode.INVALID_QUERY, "搜索内容最多 " + MAX_LENGTH + " 个字");
        }
        Map<String, SessionHit> hits = new LinkedHashMap<>();
        for (Asked a : asked(scope, text)) {
            hits.put(a.session().id(), new SessionHit(a.session(), a.question()));
        }
        for (Session s : titled(scope, text)) {
            hits.putIfAbsent(s.id(), new SessionHit(s, null));
        }
        return hits.values().stream()
                .sorted(
                        Comparator.comparing((SessionHit h) -> !h.session().pinned())
                                .thenComparing(
                                        h -> h.session().createdAt(), Comparator.reverseOrder())
                                .thenComparing(h -> h.session().id()))
                .limit(MAX_HITS)
                .toList();
    }

    private List<Session> titled(Scope scope, String text) {
        return jdbc.sql(
                        "SELECT "
                                + COLUMNS
                                + " WHERE s.tenant = ? AND s.owner = ? AND LOWER(s.title) LIKE ?"
                                + " ESCAPE '!'"
                                + ORDER
                                + " LIMIT "
                                + MAX_HITS)
                .params(scope.tenant(), scope.userId(), contains(text))
                .query(JdbcSessionStore::row)
                .list();
    }

    /** Each conversation's latest question with the text, for the first {@link #MAX_HITS} of them. */
    private List<Asked> asked(Scope scope, String text) {
        // 问句存放在事件 JSON 中。先按转义后的文本在库内粗筛，再核对问句本身，避免命中字段名或数据集名称。
        String quoted = json.writeValueAsString(text);
        String wanted = lower(text);
        Map<String, Asked> found = new LinkedHashMap<>();
        try (Stream<Asked> rows =
                jdbc
                        .sql(
                                "SELECT e.payload, "
                                        + COLUMNS
                                        + " JOIN session_event e ON e.session_id = s.id"
                                        + " WHERE s.tenant = ? AND s.owner = ? AND e.type = ?"
                                        + " AND LOWER(e.payload) LIKE ? ESCAPE '!'"
                                        + ORDER
                                        + ", e.seq DESC")
                        .params(
                                scope.tenant(),
                                scope.userId(),
                                EventType.USER_MESSAGE,
                                contains(quoted.substring(1, quoted.length() - 1)))
                        .query((rs, n) ->
                                new Asked(
                                        JdbcSessionStore.row(rs, n),
                                        question(rs.getString("payload"))))
                        .stream()) {
            var it = rows.iterator();
            while (it.hasNext() && found.size() < MAX_HITS) {
                Asked a = it.next();
                if (lower(a.question()).contains(wanted)) {
                    found.putIfAbsent(a.session().id(), a);
                }
            }
        }
        return new ArrayList<>(found.values());
    }

    private String question(String payload) {
        return json.readTree(payload).path("text").asString("");
    }

    /** A LIKE pattern for the literal text, with {@code !} as the escape character. */
    static String contains(String text) {
        return "%" + lower(text).replace("!", "!!").replace("%", "!%").replace("_", "!_") + "%";
    }

    private static String lower(String s) {
        return s.toLowerCase(Locale.ROOT);
    }
}
