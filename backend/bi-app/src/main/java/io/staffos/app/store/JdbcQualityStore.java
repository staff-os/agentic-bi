package io.staffos.app.store;

import io.staffos.quality.QualityResult;
import io.staffos.quality.QualityRule;
import io.staffos.quality.QualityStore;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.util.List;
import java.util.Optional;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/** Quality rules and results in dataset_quality. */
@Component
public class JdbcQualityStore implements QualityStore {
    private static final String SELECT =
            "SELECT tenant, dataset, rule_json, result_json, updated_by, updated_at FROM"
                    + " dataset_quality";

    private final JdbcClient jdbc;
    private final JsonMapper json;

    public JdbcQualityStore(JdbcClient jdbc, JsonMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    @Override
    public Optional<Entry> find(String tenant, String dataset) {
        return jdbc.sql(SELECT + " WHERE tenant = ? AND dataset = ?")
                .params(tenant, dataset)
                .query(this::entry)
                .optional();
    }

    @Override
    public List<Entry> enabled() {
        return jdbc.sql(SELECT + " WHERE enabled = TRUE ORDER BY tenant, dataset")
                .query(this::entry)
                .list();
    }

    @Override
    public List<Entry> list(String tenant) {
        return jdbc.sql(SELECT + " WHERE tenant = ? ORDER BY dataset")
                .param(tenant)
                .query(this::entry)
                .list();
    }

    @Override
    public void save(Entry e) {
        Object[] values = {
            e.rule().enabled(),
            json.writeValueAsString(e.rule()),
            e.updatedBy(),
            Timestamp.from(e.updatedAt()),
            e.tenant(),
            e.dataset()
        };
        int n =
                jdbc.sql(
                                "UPDATE dataset_quality SET enabled = ?, rule_json = ?, result_json"
                                    + " = NULL, updated_by = ?, updated_at = ? WHERE tenant = ? AND"
                                    + " dataset = ?")
                        .params(values)
                        .update();
        if (n == 0) {
            try {
                jdbc.sql(
                                "INSERT INTO dataset_quality (enabled, rule_json, updated_by,"
                                        + " updated_at, tenant, dataset) VALUES (?, ?, ?, ?, ?, ?)")
                        .params(values)
                        .update();
            } catch (DuplicateKeyException ex) {
                save(e);
            }
        }
    }

    @Override
    public boolean finish(Entry e, QualityResult result) {
        return jdbc.sql(
                                "UPDATE dataset_quality SET result_json = ?"
                                        + " WHERE tenant = ? AND dataset = ? AND rule_json = ?")
                        .params(
                                json.writeValueAsString(result),
                                e.tenant(),
                                e.dataset(),
                                json.writeValueAsString(e.rule()))
                        .update()
                > 0;
    }

    private Entry entry(ResultSet rs, int row) throws SQLException {
        String result = rs.getString("result_json");
        return new Entry(
                rs.getString("tenant"),
                rs.getString("dataset"),
                json.readValue(rs.getString("rule_json"), QualityRule.class),
                rs.getString("updated_by"),
                rs.getTimestamp("updated_at").toInstant(),
                result == null ? null : json.readValue(result, QualityResult.class));
    }
}
