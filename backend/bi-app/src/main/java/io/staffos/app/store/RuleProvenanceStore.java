package io.staffos.app.store;

import io.staffos.semantic.model.RuleProvenance;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** Tenant-isolated JDBC store for {@link RuleProvenance} bindings (V42). */
@Repository
public class RuleProvenanceStore {
  private final JdbcTemplate jdbc;

  public RuleProvenanceStore(JdbcTemplate jdbc) {
    this.jdbc = jdbc;
  }

  public void save(String tenant, String objectKind, String objectKey, RuleProvenance provenance) {
    jdbc.update(
        "DELETE FROM semantic_rule_provenance WHERE tenant = ? AND object_kind = ? AND object_key = ?",
        tenant,
        objectKind,
        objectKey);
    jdbc.update(
        """
        INSERT INTO semantic_rule_provenance (
          tenant, object_kind, object_key, source_type, source_reference,
          source_sql_hash, node_fingerprint, extracted_at
        ) VALUES (?, ?, ?, ?, ?, ?, ?, ?)
        """,
        tenant,
        objectKind,
        objectKey,
        provenance.sourceType(),
        provenance.sourceReference(),
        provenance.sourceSqlHash(),
        provenance.nodeFingerprint(),
        Timestamp.from(provenance.extractedAt()));
  }

  public Optional<RuleProvenance> find(String tenant, String objectKind, String objectKey) {
    return jdbc
        .query(
            """
            SELECT source_type, source_reference, source_sql_hash, node_fingerprint, extracted_at
            FROM semantic_rule_provenance
            WHERE tenant = ? AND object_kind = ? AND object_key = ?
            """,
            this::mapRow,
            tenant,
            objectKind,
            objectKey)
        .stream()
        .findFirst();
  }

  private RuleProvenance mapRow(ResultSet rs, int rowNum) throws SQLException {
    Timestamp ts = rs.getTimestamp("extracted_at");
    return new RuleProvenance(
        rs.getString("source_type"),
        rs.getString("source_reference"),
        rs.getString("source_sql_hash"),
        rs.getString("node_fingerprint"),
        ts == null ? Instant.EPOCH : ts.toInstant());
  }
}
