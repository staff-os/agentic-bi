package io.staffos.app.store;

import io.staffos.evolution.CardStatus;
import io.staffos.evolution.CardType;
import io.staffos.evolution.ReplayReport;
import io.staffos.evolution.SettlementCard;
import io.staffos.evolution.SettlementCardStore;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/** Settlement cards in settlement_card. */
@Component
public class JdbcSettlementCardStore implements SettlementCardStore {
    private static final String SELECT =
            "SELECT id, card_type, title, proposal, evidence, proposed_by, status, confirmed_by,"
                + " caliber_id, replay, created_at, tenant FROM settlement_card WHERE tenant = ?";
    private static final TypeReference<Map<String, Object>> PROPOSAL = new TypeReference<>() {};

    private final JdbcClient jdbc;
    private final JsonMapper json = JsonMapper.builder().build();

    public JdbcSettlementCardStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public void insert(SettlementCard c, String sessionId) {
        jdbc.sql(
                        "INSERT INTO settlement_card (id, tenant, card_type, title, proposal,"
                            + " evidence, session_id, proposed_by, status, created_at) VALUES (?,"
                            + " ?, ?, ?, ?, ?, ?, ?, ?, ?)")
                .params(
                        c.id(),
                        c.tenant(),
                        c.type().name(),
                        c.title(),
                        json.writeValueAsString(c.proposal()),
                        c.evidence(),
                        sessionId,
                        c.proposedBy(),
                        c.status().name(),
                        Timestamp.from(c.createdAt()))
                .update();
    }

    @Override
    public List<SettlementCard> list(String tenant) {
        return jdbc.sql(SELECT + " ORDER BY created_at, id").param(tenant).query(this::row).list();
    }

    @Override
    public Optional<SettlementCard> find(String tenant, String id) {
        return jdbc.sql(SELECT + " AND id = ?").params(tenant, id).query(this::row).optional();
    }

    @Override
    public boolean update(SettlementCard c, CardStatus expected) {
        ReplayReport replay = c.replay();
        return jdbc.sql(
                                "UPDATE settlement_card SET status = ?, confirmed_by = ?,"
                                    + " caliber_id = ?, replay = ? WHERE tenant = ? AND id = ? AND"
                                    + " status = ?")
                        .params(
                                c.status().name(),
                                c.confirmedBy(),
                                c.caliber(),
                                replay == null ? null : json.writeValueAsString(replay),
                                c.tenant(),
                                c.id(),
                                expected.name())
                        .update()
                == 1;
    }

    @Override
    public void forgetEvidence(String tenant, String sessionId) {
        jdbc.sql("UPDATE settlement_card SET evidence = '' WHERE tenant = ? AND session_id = ?")
                .params(tenant, sessionId)
                .update();
    }

    private SettlementCard row(ResultSet rs, int row) throws SQLException {
        String replay = rs.getString(10);
        return new SettlementCard(
                rs.getString(1),
                CardType.valueOf(rs.getString(2)),
                rs.getString(3),
                json.readValue(rs.getString(4), PROPOSAL),
                rs.getString(5),
                rs.getString(6),
                CardStatus.valueOf(rs.getString(7)),
                rs.getString(8),
                rs.getString(9),
                replay == null ? null : json.readValue(replay, ReplayReport.class),
                rs.getTimestamp(11).toInstant(),
                rs.getString(12));
    }
}
