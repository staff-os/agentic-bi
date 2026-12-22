package io.staffos.app.store;

import io.staffos.modeling.ReviewState;
import io.staffos.modeling.ReviewStore;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.jspecify.annotations.Nullable;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/** Differences between published datasets and their data, in the dataset_review table. */
@Component
public class JdbcReviewStore implements ReviewStore {
  private static final String SELECT =
      "SELECT dataset, findings, ignored, checked_at, attempted_at FROM dataset_review";

  private final JdbcClient jdbc;
  private final JsonMapper json;

  public JdbcReviewStore(JdbcClient jdbc, JsonMapper json) {
    this.jdbc = jdbc;
    this.json = json;
  }

  @Override
  public Optional<ReviewState> find(String dataset) {
    return jdbc.sql(SELECT + " WHERE dataset = ?").param(dataset).query(this::state).optional();
  }

  @Override
  public List<ReviewState> list() {
    return jdbc.sql(SELECT + " ORDER BY dataset").query(this::state).list();
  }

  @Override
  public void save(ReviewState s) {
    Object[] values = {
      json.writeValueAsString(s.findings()),
      json.writeValueAsString(s.ignored()),
      timestamp(s.checkedAt()),
      Timestamp.from(s.attemptedAt()),
      s.dataset()
    };
    int n =
        jdbc.sql(
                "UPDATE dataset_review SET findings = ?, ignored = ?, checked_at = ?,"
                    + " attempted_at = ? WHERE dataset = ?")
            .params(values)
            .update();
    if (n == 0) {
      try {
        jdbc.sql(
                "INSERT INTO dataset_review (findings, ignored, checked_at, attempted_at, dataset)"
                    + " VALUES (?, ?, ?, ?, ?)")
            .params(values)
            .update();
      } catch (DuplicateKeyException e) {
        save(s);
      }
    }
  }

  private ReviewState state(ResultSet rs, int row) throws SQLException {
    Timestamp checked = rs.getTimestamp("checked_at");
    return new ReviewState(
        rs.getString("dataset"),
        List.of(json.readValue(rs.getString("findings"), ReviewState.Finding[].class)),
        List.of(json.readValue(rs.getString("ignored"), String[].class)),
        checked == null ? null : checked.toInstant(),
        rs.getTimestamp("attempted_at").toInstant());
  }

  private static @Nullable Timestamp timestamp(@Nullable Instant t) {
    return t == null ? null : Timestamp.from(t);
  }
}
