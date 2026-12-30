package io.staffos.app;

import static org.hamcrest.Matchers.greaterThan;
import static org.hamcrest.Matchers.greaterThanOrEqualTo;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;

/** 统一语义工作台、AI 建模草案与创建前防重检测接口回归测试。 */
class WorkbenchApiTest extends ApiTestSupport {

    @Test
    void workbenchReturnsVisibleAssetOverviewAndDomainCards() throws Exception {
        String steward = token("sam");
        mvc.perform(as(get("/api/v1/semantic/workbench"), steward))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.summary.domainCount", greaterThan(0)))
                .andExpect(jsonPath("$.summary.datasetCount", greaterThan(0)))
                .andExpect(jsonPath("$.summary.metricCount", greaterThan(0)))
                .andExpect(jsonPath("$.domains.length()", greaterThan(0)));
    }

    @Test
    void aiDraftRequiresStewardAndReturnsStructuredCandidatesWithDuplicates() throws Exception {
        String guest = token("guest");
        mvc.perform(json(post("/api/v1/semantic/ai-draft"), guest, q("{'prompt':'交易订单 GMV'}")))
                .andExpect(status().isForbidden());

        String steward = token("sam");
        mvc.perform(json(post("/api/v1/semantic/ai-draft"), steward, q("{'prompt':'交易'}")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.matchedDatasets.length()", greaterThan(0)))
                .andExpect(jsonPath("$.suggestedMetrics.length()", greaterThanOrEqualTo(0)))
                .andExpect(jsonPath("$.notices.length()", greaterThan(0)));
    }

    @Test
    void checkDuplicatesDetectsSimilarNameAndRespectsVisibility() throws Exception {
        String steward = token("sam");
        mvc.perform(
                        json(
                                post("/api/v1/metrics/check-duplicates"),
                                steward,
                                q("{'name':'GMV','synonyms':['成交额']}")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].metricKey").value("gmv"))
                .andExpect(jsonPath("$[0].matchType").value("SIMILAR_NAME"));

        String guest = token("guest");
        mvc.perform(
                        json(
                                post("/api/v1/metrics/check-duplicates"),
                                guest,
                                q("{'name':'GMV','synonyms':['成交额']}")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(0));
    }
}
