package io.staffos.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** Attribution reports as Markdown files, for exactly those allowed to read them. */
class ReportDownloadApiTest extends ApiTestSupport {
    /** 等待自动归因完成，返回已审查报告的下载地址。 */
    private String report(String token) throws Exception {
        String sid =
                JsonPath.read(
                        body(json(post("/api/v1/sessions"), token, q("{'title':'归因'}"))), "$.id");
        String base = "/api/v1/sessions/" + sid;
        mvc.perform(json(post(base + "/messages"), token, q("{'text':'为什么上周华东GMV下滑了'}")))
                .andExpect(status().isAccepted());
        return base + "/reports/" + waitFor(base, token, "report", 1).get("seq") + "/markdown";
    }

    private Map<String, Object> waitFor(String base, String token, String type, int turns)
            throws Exception {
        long deadline = System.nanoTime() + Duration.ofSeconds(60).toNanos();
        while (true) {
            List<Map<String, Object>> log = list(body(as(get(base + "/history"), token)), "$");
            if (log.stream().filter(e -> "turn_done".equals(e.get("type"))).count() >= turns) {
                return log.stream()
                        .filter(e -> type.equals(e.get("type")))
                        .findFirst()
                        .orElseThrow();
            }
            assertThat(System.nanoTime()).as("turn finished").isLessThan(deadline);
            Thread.sleep(100);
        }
    }

    private String file(String url, String token) throws Exception {
        var res =
                mvc.perform(as(get(url), token))
                        .andExpect(status().isOk())
                        .andReturn()
                        .getResponse();
        assertThat(res.getContentType()).startsWith("text/markdown");
        assertThat(res.getHeader("Content-Disposition")).startsWith("attachment;").contains(".md");
        return res.getContentAsString(StandardCharsets.UTF_8);
    }

    @Test
    void theFileCarriesTheReportItsPeriodCaliberAndData() throws Exception {
        String alice = token("alice");
        String url = report(alice);
        String text = file(url, alice);
        assertThat(text)
                .contains("- 提问：为什么上周华东GMV下滑了", "- 审查：通过", "## 结论", "直播推流平台故障")
                .contains("2026-12-07 至 2026-12-13", "GMV（v", "- 交易渠道日汇总，数据截至 ")
                .contains("## 筛选条件\n\n- 大区", "行级权限：", "## 分析步骤")
                .doesNotContain("未记录", "（未完成）");
        // 没有 SQL 查看权限：不出现 SQL、物理表和聚合表达式。
        assertThat(text)
                .doesNotContainIgnoringCase("select ")
                .doesNotContain("SQL", "fct_", "SUM(");

        for (String other : List.of("bob", "ada")) {
            mvc.perform(as(get(url), token(other))).andExpect(status().isForbidden());
        }
        mvc.perform(as(get(url.replaceAll("reports/\\d+", "reports/1")), alice))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.message").value("没有找到这份报告"));
    }

    @Test
    void sqlIsIncludedForThoseWhoMaySeeItUntilPermissionsChange() throws Exception {
        String sam = token("sam");
        String url = report(sam);
        assertThat(file(url, sam)).contains("## 执行 SQL", "```sql\nWITH");

        // 任何数据权限调整都会推进租户的权限版本，旧报告不能再按原样导出。
        String ada = token("ada");
        String groups = "/api/v1/permissions/groups";
        String id =
                JsonPath.read(
                        body(json(post(groups), ada, q("{'name':'报告验收','members':['sam']}"))),
                        "$.id");
        mvc.perform(as(delete(groups + "/" + id), ada)).andExpect(status().isOk());
        mvc.perform(as(get(url), sam))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.message").value("数据权限在报告生成后有调整，请重新分析后再下载"));
    }
}
