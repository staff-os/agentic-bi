package io.staffos.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;

class ResourceApiTest extends ApiTestSupport {
    @Test
    void physicalReadsAreCountedWithoutCopyingSqlOrScope() throws Exception {
        String path = "/api/v1/diagnostics/resources";
        String alice = token("alice");
        String admin = token("ada");
        mvc.perform(as(get(path), alice)).andExpect(status().isForbidden());
        String query =
                q(
                        "{'version':'semq/v1','metrics':['gmv'],'dimensions':['area'],'time':{'range':{'relative':'last_n_days','n':7}},'options':{'cache':'bypass'}}");
        mvc.perform(json(post("/api/v1/query"), alice, query)).andExpect(status().isOk());
        String response = body(as(get(path), admin));
        assertThat(response)
                .contains("SEMANTIC", "DONE", "tenantLimit")
                .doesNotContain("alice", "gmv", "warehouse", "ds_trade", "SELECT", "area");
    }
}
