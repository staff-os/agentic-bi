package io.staffos.query.gateway;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import org.junit.jupiter.api.Test;

class GatewayDialectsTest {
    @Test
    void aliasesAndInvalidNames() {
        assertThat(GatewayDialects.of("Doris")).isSameAs(GatewayDialects.of("starrocks"));
        assertThat(GatewayDialects.of("PostgreSQL")).isSameAs(GatewayDialects.of("postgres"));
        assertThatIllegalArgumentException().isThrownBy(() -> GatewayDialects.of("unknown"));
    }
}
