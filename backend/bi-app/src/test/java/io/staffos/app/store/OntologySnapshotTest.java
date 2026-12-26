package io.staffos.app.store;

import static org.assertj.core.api.Assertions.assertThat;

import io.staffos.query.demo.DemoModel;
import io.staffos.semantic.model.OntologyAsset;
import io.staffos.semantic.model.OntologyAsset.Kind;
import io.staffos.semantic.model.SemanticModel;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/** 用独立元数据库模拟两个节点，确认版本刷新和旧快照兼容。 */
class OntologySnapshotTest {
    @Test
    void publishesAndRestoresOnlyExplicitTenantDefinitions() {
        var dataSource =
                new DriverManagerDataSource(
                        "jdbc:h2:mem:" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1", "sa", "");
        var jdbc = JdbcClient.create(dataSource);
        jdbc.sql(
                        "CREATE TABLE semantic_snapshot(id INT PRIMARY KEY, revision BIGINT,"
                                + " payload TEXT)")
                .update();
        jdbc.sql("INSERT INTO semantic_snapshot VALUES (1,0,NULL)").update();
        JsonMapper json = JsonMapper.builder().build();
        SemanticModel base = DemoModel.load(LocalDate.of(2026, 3, 31));
        var first = new SharedSemantics(base, jdbc, json);
        var second = new SharedSemantics(base, jdbc, json);
        first.start();
        second.start();
        var asset =
                new OntologyAsset(
                        "a1",
                        1,
                        Kind.OBJECT,
                        "day_sales",
                        "交易汇总",
                        "trade",
                        "admin",
                        "ds_trade",
                        List.of("province", "channel", "dt"),
                        "省份 × 渠道 × 日",
                        List.of(),
                        null,
                        List.of(),
                        List.of("gmv"),
                        null,
                        null);
        first.update(b -> b.putOntologyAsset(asset, "tenant_a"));
        assertThat(second.forTenant("tenant_a").ontologyAssets()).isEmpty();
        second.refresh();
        assertThat(second.forTenant("tenant_a").ontologyAssets()).containsExactly(asset);
        assertThat(second.forTenant("tenant_b").ontologyAssets()).isEmpty();
        second.update(b -> b.putOntologyAsset(asset.withIdentity("a1", 2), "tenant_a"));
        first.refresh();
        assertThat(first.forTenant("tenant_a").ontologyAsset("a1"))
                .contains(asset.withIdentity("a1", 2));

        var payload =
                (ObjectNode)
                        json.readTree(
                                jdbc.sql("SELECT payload FROM semantic_snapshot WHERE id=1")
                                        .query(String.class)
                                        .single());
        // 归属丢失的定义不得成为共享定义。
        ((ObjectNode) payload.path("owners")).remove("ontology:a1");
        jdbc.sql("UPDATE semantic_snapshot SET revision=revision+1,payload=? WHERE id=1")
                .param(json.writeValueAsString(payload))
                .update();
        first.refresh();
        assertThat(first.forTenant("tenant_a").ontologyAssets()).isEmpty();
        assertThat(first.forTenant("tenant_b").ontologyAssets()).isEmpty();

        // W8 之前的快照没有业务定义集合。
        payload.remove("ontologyAssets");
        jdbc.sql("UPDATE semantic_snapshot SET revision=revision+1,payload=? WHERE id=1")
                .param(json.writeValueAsString(payload))
                .update();
        var restarted = new SharedSemantics(base, jdbc, json);
        restarted.start();
        assertThat(restarted.current().ontologyAssets()).isEmpty();
        assertThat(restarted.forTenant("tenant_a").metric("gmv")).isPresent();
    }
}
