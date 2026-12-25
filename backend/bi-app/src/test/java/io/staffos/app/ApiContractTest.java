package io.staffos.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.SerializationFeature;
import tools.jackson.databind.json.JsonMapper;

/**
 * The OpenAPI document is a reviewed contract: any API change shows up as a diff of
 * docs/api/openapi.json. Regenerate with {@code -Dcontract.update=true}.
 */
class ApiContractTest extends ApiTestSupport {
    private static final Path CONTRACT = Path.of("..", "..", "docs", "api", "openapi.json");

    @Test
    void theApiMatchesTheCommittedContract() throws Exception {
        JsonMapper json =
                JsonMapper.builder()
                        .enable(SerializationFeature.INDENT_OUTPUT)
                        .enable(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS)
                        .build();
        JsonNode live = json.readTree(body(get("/v3/api-docs")));
        ((tools.jackson.databind.node.ObjectNode) live).remove("servers");
        // Jackson indents with the platform line separator; the contract is stored with LF.
        String actual =
                json.writeValueAsString(json.treeToValue(live, Object.class)).replace("\r\n", "\n")
                        + "\n";
        if (Boolean.getBoolean("contract.update") || !Files.exists(CONTRACT)) {
            Files.createDirectories(CONTRACT.getParent());
            Files.writeString(CONTRACT, actual, StandardCharsets.UTF_8);
        }
        assertThat(actual)
                .as("API changed: review the diff and rerun with -Dcontract.update=true")
                .isEqualTo(
                        Files.readString(CONTRACT, StandardCharsets.UTF_8).replace("\r\n", "\n"));
    }
}
