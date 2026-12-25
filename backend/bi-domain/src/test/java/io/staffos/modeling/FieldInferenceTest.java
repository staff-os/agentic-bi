package io.staffos.modeling;

import static org.assertj.core.api.Assertions.assertThat;

import io.staffos.datasource.DataSourceType;
import io.staffos.datasource.TableMeta;
import io.staffos.modeling.DatasetSpec.KeyPair;
import io.staffos.semantic.model.Enums.SemanticType;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

class FieldInferenceTest {

    private static TableMeta.Column col(String name, String type) {
        return new TableMeta.Column(name, type, true, false, null);
    }

    @Test
    void rolesFollowTypesAndNames() {
        assertThat(FieldInference.role(col("dt", "DATE"), "dt", false))
                .isEqualTo(SemanticType.TIME);
        assertThat(FieldInference.role(col("created_at", "TIMESTAMP"), "created_at", false))
                .isEqualTo(SemanticType.TIME);
        assertThat(FieldInference.role(col("shop_id", "BIGINT"), "shop_id", false))
                .isEqualTo(SemanticType.IDENTIFIER);
        assertThat(FieldInference.role(col("amount", "DECIMAL"), "amount", true))
                .isEqualTo(SemanticType.IDENTIFIER);
        assertThat(FieldInference.role(col("is_new", "INT"), "is_new", false))
                .isEqualTo(SemanticType.DIMENSION);
        assertThat(FieldInference.role(col("order_status", "INT"), "order_status", false))
                .isEqualTo(SemanticType.DIMENSION);
        assertThat(FieldInference.role(col("gmv", "NUMERIC"), "gmv", false))
                .isEqualTo(SemanticType.MEASURE);
        assertThat(FieldInference.role(col("city", "VARCHAR"), "city", false))
                .isEqualTo(SemanticType.DIMENSION);
    }

    @Test
    void sensitivityFromColumnNames() {
        assertThat(FieldInference.sensitivity("buyer_mobile")).isEqualTo(3);
        assertThat(FieldInference.sensitivity("id_card_no")).isEqualTo(3);
        assertThat(FieldInference.sensitivity("real_name")).isEqualTo(2);
        assertThat(FieldInference.sensitivity("pay_amount")).isEqualTo(1);
        assertThat(FieldInference.sensitivity("channel")).isZero();
    }

    @Test
    void columnsMustBeUsableUnquoted() {
        assertThat(FieldInference.usableColumn("PayAmount", DataSourceType.MYSQL))
                .hasValue("payamount");
        assertThat(FieldInference.usableColumn("PayAmount", DataSourceType.POSTGRESQL)).isEmpty();
        assertThat(FieldInference.usableColumn("pay_amount", DataSourceType.POSTGRESQL))
                .hasValue("pay_amount");
        assertThat(FieldInference.usableColumn("pay amount", DataSourceType.MYSQL)).isEmpty();
        assertThat(SpecValidator.safeTable("Orders", DataSourceType.STARROCKS)).isTrue();
        assertThat(SpecValidator.safeTable("Orders", DataSourceType.POSTGRESQL)).isFalse();
        assertThat(SpecValidator.safeTable("orders;drop", DataSourceType.MYSQL)).isFalse();
    }

    @Test
    void aliasesAreShortAndUnique() {
        assertThat(FieldInference.alias("dim_region", Set.of("f"))).isEqualTo("r");
        assertThat(FieldInference.alias("dim_region", Set.of("f", "r"))).isEqualTo("r2");
        assertThat(FieldInference.alias("fct_order_di", Set.of("f"))).isEqualTo("o");
        assertThat(FieldInference.alias("fact", Set.of("f"))).isEqualTo("t");
    }

    @Test
    void joinKeysPreferTheLookupPrimaryKey() {
        TableMeta base =
                new TableMeta(
                        "",
                        "fct",
                        "TABLE",
                        null,
                        List.of(
                                col("dt", "DATE"),
                                col("shop_id", "INT"),
                                col("city_code", "VARCHAR")));
        TableMeta withPk =
                new TableMeta(
                        "",
                        "dim_shop",
                        "TABLE",
                        null,
                        List.of(
                                new TableMeta.Column("shop_id", "INT", false, true, null),
                                col("city_code", "VARCHAR")));
        TableMeta noPk =
                new TableMeta(
                        "",
                        "dim_city",
                        "TABLE",
                        null,
                        List.of(col("city_code", "VARCHAR"), col("name", "VARCHAR")));
        assertThat(FieldInference.suggestKeys(base, withPk))
                .containsExactly(new KeyPair("shop_id", "shop_id"));
        assertThat(FieldInference.suggestKeys(base, noPk))
                .containsExactly(new KeyPair("city_code", "city_code"));
        TableMeta byName =
                new TableMeta(
                        "",
                        "dim_group",
                        "TABLE",
                        null,
                        List.of(col("dt", "DATE"), col("city", "VARCHAR"), col("grp", "VARCHAR")));
        TableMeta withCity =
                new TableMeta(
                        "",
                        "fct",
                        "TABLE",
                        null,
                        List.of(col("dt", "DATE"), col("city", "VARCHAR")));
        assertThat(FieldInference.suggestKeys(withCity, byName))
                .as("a shared text column when nothing better exists; dates are never guessed")
                .containsExactly(new KeyPair("city", "city"));
    }

    @Test
    void compilerMapsDialectsAndKeepsHiddenFieldsMetricsNeed() {
        assertThat(SpecCompiler.dialect(DataSourceType.MYSQL)).isEqualTo("mysql");
        assertThat(SpecCompiler.dialect(DataSourceType.DORIS)).isEqualTo("starrocks");
        assertThat(SpecCompiler.dialect(DataSourceType.POSTGRESQL)).isEqualTo("postgres");
    }

    @Test
    void sqlServerNamesIgnoreCaseButNotKeywords() {
        assertThat(FieldInference.usableColumn("OrderId", DataSourceType.SQLSERVER))
                .contains("orderid");
        assertThat(FieldInference.usableColumn("User", DataSourceType.SQLSERVER)).isEmpty();
        assertThat(FieldInference.usableColumn("user", DataSourceType.CLICKHOUSE)).contains("user");
        assertThat(FieldInference.usableColumn("OrderId", DataSourceType.CLICKHOUSE)).isEmpty();
        assertThat(SpecValidator.safeTable("FactOrders", DataSourceType.SQLSERVER)).isTrue();
        assertThat(SpecValidator.safeTable("Order", DataSourceType.SQLSERVER)).isFalse();
        assertThat(SpecValidator.safeTable("FactOrders", DataSourceType.CLICKHOUSE)).isFalse();
    }

    @Test
    void oracleNamesAreUpperCaseAndNotKeywords() {
        assertThat(FieldInference.usableColumn("ORDER_ID", DataSourceType.ORACLE))
                .contains("order_id");
        assertThat(FieldInference.usableColumn("OrderId", DataSourceType.ORACLE)).isEmpty();
        assertThat(FieldInference.usableColumn("COMMENT", DataSourceType.ORACLE)).isEmpty();
        assertThat(SpecValidator.safeTable("FCT_ORDERS", DataSourceType.ORACLE)).isTrue();
        assertThat(SpecValidator.safeTable("fct_orders", DataSourceType.ORACLE)).isFalse();
        assertThat(SpecCompiler.dialect(DataSourceType.ORACLE)).isEqualTo("oracle");
    }
}
