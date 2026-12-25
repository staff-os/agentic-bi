package io.staffos.query;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.common.Scope;
import io.staffos.query.acl.DatasetPolicies;
import io.staffos.semantic.model.SemanticModel;
import io.staffos.semantic.model.SemanticModel.Owned;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** The engine itself refuses another tenant's objects, whatever model and role it is given. */
class TenantOwnershipTest {
    private static final String GMV = "{\"version\":\"sq/1\",\"metrics\":[\"gmv\"]}";

    private final QueryFixture fx =
            new QueryFixture(
                    DatasetPolicies.NONE,
                    m ->
                            m.toBuilder()
                                    .own(Owned.DATASET, "ds_trade", "ours")
                                    .own(Owned.TABLE, "warehouse.fct_trade_di", "ours")
                                    .build());

    private static Scope admin(String tenant) {
        return new Scope(tenant, "w", "root", Set.of(Scope.ADMIN), Map.of(), 3);
    }

    @Test
    void queriesCompileOnlyForTheOwner() {
        var query = fx.service.parser().parse(GMV);
        assertThat(fx.service.execute(query, admin("ours")).rows()).isNotEmpty();
        SemanticModel whole = fx.semantics.current();
        assertThatThrownBy(() -> fx.service.execute(query, admin("theirs")))
                .isInstanceOf(BiException.class);
        assertThatThrownBy(() -> fx.service.compile(query, whole, admin("theirs")))
                .as("a model passed in unfiltered")
                .isInstanceOf(BiException.class)
                .satisfies(e -> assertThat(e.getMessage()).doesNotContain("ds_trade"));
    }

    @Test
    void theSqlGatewayDoesNotKnowTheOthersTables() {
        String sql = "SELECT COUNT(*) AS n FROM fct_trade_di";
        assertThat(fx.gateway.execute(sql, "warehouse", admin("ours")).rows()).hasSize(1);
        assertThatThrownBy(() -> fx.gateway.execute(sql, "warehouse", admin("theirs")))
                .isInstanceOf(BiException.class)
                .extracting(e -> ((BiException) e).code())
                .isIn(ErrorCode.NOT_FOUND, ErrorCode.PERMISSION_DENIED, ErrorCode.UNSAFE_SQL);
    }
}
