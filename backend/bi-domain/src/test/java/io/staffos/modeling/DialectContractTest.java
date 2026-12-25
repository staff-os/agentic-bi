package io.staffos.modeling;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import io.staffos.datasource.DataSourceType;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class DialectContractTest {
    @ParameterizedTest
    @CsvSource({
        "H2,h2,LENGTH(x)",
        "FILE,h2,LENGTH(x)",
        "POSTGRESQL,postgres,LENGTH(x)",
        "MYSQL,mysql,CHAR_LENGTH(x)",
        "STARROCKS,starrocks,CHAR_LENGTH(x)",
        "DORIS,starrocks,CHAR_LENGTH(x)",
        "SQLSERVER,sqlserver,(LEN(x + N'_') - 1)",
        "CLICKHOUSE,clickhouse,lengthUTF8(x)"
    })
    void publishedNamesAndFunctions(DataSourceType type, String name, String length) {
        assertThat(SpecCompiler.dialect(type)).isEqualTo(name);
        CalcRenderer renderer = CalcRenderer.of(name);
        assertThat(renderer.length("x")).isEqualTo(length);
        assertThat(renderer.limit(7)).isEqualTo(type == DataSourceType.SQLSERVER ? "" : " LIMIT 7");
    }

    @Test
    void oracleLimitsRowsItsOwnWay() {
        assertThat(SpecCompiler.dialect(DataSourceType.ORACLE)).isEqualTo("oracle");
        assertThat(CalcRenderer.of("oracle").length("x")).isEqualTo("LENGTH(x)");
        assertThat(CalcRenderer.of("oracle").limit(7)).isEqualTo(" FETCH FIRST 7 ROWS ONLY");
    }

    @Test
    void canonicalNamesAndAliases() {
        assertThat(CalcRenderer.of("PostgreSQL")).isSameAs(CalcRenderer.of("postgres"));
        assertThat(CalcRenderer.of("DORIS")).isSameAs(CalcRenderer.of("starrocks"));
        assertThatIllegalArgumentException().isThrownBy(() -> CalcRenderer.of("unknown"));
    }

    @Test
    void concatenationKeepsNativePostgresTypesAndConvertsSqlServerFlags() {
        assertThat(CalcRenderer.of("postgresql").concatArgument("x", CalcSql.Type.NUMBER))
                .isEqualTo("x");
        assertThat(CalcRenderer.of("mysql").concatArgument("x", CalcSql.Type.NUMBER))
                .isEqualTo("CAST(x AS CHAR)");
        assertThat(CalcRenderer.of("sqlserver").concatArgument("x", CalcSql.Type.BOOL))
                .isEqualTo("CAST(CASE WHEN x THEN 1 WHEN NOT x THEN 0 END AS NVARCHAR(4000))");
    }

    @Test
    void unsupportedSourcesCannotBecomeFileBackedH2() {
        for (DataSourceType type : DataSourceType.values()) {
            if (!type.available()) {
                assertThatIllegalArgumentException().isThrownBy(() -> SpecCompiler.dialect(type));
            }
        }
    }
}
