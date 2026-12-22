package io.staffos.app.store;

import io.staffos.agent.event.EventType;
import io.staffos.evolution.AskedQuestions;
import io.staffos.evolution.CardStatus;
import io.staffos.evolution.CardType;
import io.staffos.evolution.CheckReport;
import io.staffos.evolution.ProposalStore;
import io.staffos.evolution.SettlementCard;
import io.staffos.evolution.WordChoices;
import io.staffos.semantic.model.BusinessTerm;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.jspecify.annotations.Nullable;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Settlement cards in semantic_proposal, and the messages behind them. */
@Component
public class JdbcProposalStore implements ProposalStore, AskedQuestions, WordChoices {
  /** Cards shown in the queue. */
  private static final int MAX_LISTED = 200;

  private static final int MAX_WORDS = 2000;
  private static final TypeReference<Map<String, Object>> MAP = new TypeReference<>() {};
  private static final String CARD =
      """
      SELECT p.*,
        (SELECT COUNT(DISTINCT s.user_id) FROM semantic_proposal_source s
          WHERE s.proposal_id = p.id) AS people,
        (SELECT COUNT(*) FROM semantic_proposal_source s WHERE s.proposal_id = p.id) AS times,
        (SELECT s.words FROM semantic_proposal_source s WHERE s.proposal_id = p.id
          ORDER BY s.created_at DESC, s.session_id DESC LIMIT 1) AS words
      FROM semantic_proposal p
      """;

  private final JdbcClient jdbc;
  private final JsonMapper json;

  public JdbcProposalStore(JdbcClient jdbc, JsonMapper json) {
    this.jdbc = jdbc;
    this.json = json;
  }

  @Override
  public List<SettlementCard> list(String tenant) {
    return jdbc.sql(
            CARD
                + " WHERE p.tenant = ?"
                + " ORDER BY CASE WHEN p.open_key IS NULL THEN 1 ELSE 0 END, p.updated_at DESC,"
                + " p.id DESC LIMIT "
                + MAX_LISTED)
        .param(tenant)
        .query(this::card)
        .list();
  }

  @Override
  public Optional<SettlementCard> find(String id) {
    return jdbc.sql(CARD + " WHERE p.id = ?").param(id).query(this::card).optional();
  }

  @Override
  public Optional<SettlementCard> latest(String tenant, String fingerprint) {
    return jdbc.sql(
            CARD
                + " WHERE p.tenant = ? AND p.fingerprint = ?"
                + " ORDER BY p.created_at DESC, p.id DESC LIMIT 1")
        .params(tenant, fingerprint)
        .query(this::card)
        .optional();
  }

  @Override
  public boolean insert(SettlementCard c, String fingerprint) {
    try {
      jdbc.sql(
              "INSERT INTO semantic_proposal (id, tenant, type, title, payload, fingerprint,"
                  + " open_key, status, proposed_by, created_at, updated_at)"
                  + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)")
          .params(
              c.id(),
              c.tenant(),
              c.type().name(),
              c.title(),
              json.writeValueAsString(c.proposal()),
              fingerprint,
              c.status().open() ? fingerprint : null,
              c.status().name(),
              c.proposedBy(),
              Timestamp.from(c.createdAt()),
              Timestamp.from(c.updatedAt()))
          .update();
      return true;
    } catch (DuplicateKeyException e) {
      return false;
    }
  }

  @Override
  public void addSource(String cardId, String sessionId, String userId, String words, Instant at) {
    try {
      jdbc.sql(
              "INSERT INTO semantic_proposal_source (proposal_id, session_id, user_id, words,"
                  + " created_at) VALUES (?, ?, ?, ?, ?)")
          .params(
              cardId,
              sessionId,
              userId,
              words.length() > MAX_WORDS ? words.substring(0, MAX_WORDS) : words,
              Timestamp.from(at))
          .update();
    } catch (DuplicateKeyException e) {
      // 同一会话重复说同一句话，只算一次。
      return;
    }
  }

  @Override
  public boolean update(SettlementCard next, SettlementCard previous) {
    CheckReport check = next.check();
    // 退回待确认时可能已有同内容的新卡片，此时保留新卡片。
    try {
      return jdbc.sql(
                  "UPDATE semantic_proposal SET status = ?, open_key = CASE WHEN ? THEN fingerprint"
                      + " END, caliber = ?, check_result = ?, reviewed_by = ?, review_note = ?,"
                      + " updated_at = ? WHERE id = ? AND status = ? AND updated_at = ?")
              .params(
                  next.status().name(),
                  next.status().open(),
                  next.caliber(),
                  check == null ? null : json.writeValueAsString(check),
                  next.reviewedBy(),
                  next.reviewNote(),
                  Timestamp.from(next.updatedAt()),
                  next.id(),
                  previous.status().name(),
                  Timestamp.from(previous.updatedAt()))
              .update()
          == 1;
    } catch (DuplicateKeyException e) {
      return false;
    }
  }

  @Override
  public List<String> since(String tenant, Instant time, int limit) {
    return jdbc
        .sql(
            "SELECT e.payload FROM session_event e JOIN chat_session s ON s.id = e.session_id"
                + " WHERE s.tenant = ? AND e.type = ? AND e.created_at >= ?"
                + " ORDER BY e.created_at DESC, e.session_id, e.seq DESC LIMIT ?")
        .params(tenant, EventType.ANSWER, Timestamp.from(time), limit)
        .query(String.class)
        .list()
        .stream()
        .map(p -> json.readTree(p).path("standalone").asString(""))
        .filter(q -> !q.isBlank())
        .toList();
  }

  /** A clarification about an unknown word, with the message that came next. */
  private static final String CHOICES =
      """
       FROM session_event e
       JOIN chat_session s ON s.id = e.session_id
       JOIN session_event n ON n.session_id = e.session_id AND n.type = 'user_message'
         AND n.seq = (SELECT MIN(x.seq) FROM session_event x
           WHERE x.session_id = e.session_id AND x.seq > e.seq AND x.type = 'user_message')
       WHERE e.type = 'clarification' AND e.created_at >= ?
         AND e.payload LIKE '%"unrecognized":%' AND n.payload LIKE '%"choice":%'
      """;

  @Override
  public List<String> tenants(Instant since) {
    return jdbc.sql("SELECT DISTINCT s.tenant" + CHOICES)
        .param(Timestamp.from(since))
        .query(String.class)
        .list();
  }

  @Override
  public List<Choice> choices(String tenant, Instant since, int limit) {
    return jdbc
        .sql(
            "SELECT e.session_id, s.owner AS person, e.payload AS asked, n.payload AS picked,"
                + " n.created_at"
                + CHOICES
                + " AND s.tenant = ? ORDER BY n.created_at DESC, n.session_id, n.seq LIMIT ?")
        .params(Timestamp.from(since), tenant, limit)
        .query((rs, i) -> choice(rs))
        .list()
        .stream()
        .flatMap(Optional::stream)
        .toList();
  }

  private Optional<Choice> choice(ResultSet rs) throws SQLException {
    JsonNode asked = json.readTree(rs.getString("asked"));
    JsonNode unknown = asked.path("unrecognized");
    String label = json.readTree(rs.getString("picked")).path("choice").asString("");
    String word = unknown.path("word").asString("");
    for (JsonNode option : asked.path("options")) {
      if (!word.isBlank() && option.path("label").asString("").equals(label)) {
        return Optional.of(
            new Choice(
                rs.getString("session_id"),
                rs.getString("person"),
                word,
                BusinessTerm.Kind.valueOf(unknown.path("kind").asString("METRIC")),
                option.path("value").asString(""),
                rs.getTimestamp("created_at").toInstant()));
      }
    }
    return Optional.empty();
  }

  private SettlementCard card(ResultSet rs, int n) throws SQLException {
    String check = rs.getString("check_result");
    return new SettlementCard(
        rs.getString("id"),
        CardType.valueOf(rs.getString("type")),
        rs.getString("title"),
        json.readValue(rs.getString("payload"), MAP),
        rs.getString("words"),
        rs.getInt("people"),
        rs.getInt("times"),
        rs.getString("proposed_by"),
        CardStatus.valueOf(rs.getString("status")),
        rs.getString("caliber"),
        report(check),
        rs.getString("reviewed_by"),
        rs.getString("review_note"),
        rs.getTimestamp("created_at").toInstant(),
        rs.getTimestamp("updated_at").toInstant(),
        rs.getString("tenant"));
  }

  private @Nullable CheckReport report(@Nullable String text) {
    return text == null ? null : json.readValue(text, CheckReport.class);
  }
}
