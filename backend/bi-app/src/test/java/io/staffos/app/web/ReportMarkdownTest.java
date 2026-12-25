package io.staffos.app.web;

import static org.assertj.core.api.Assertions.assertThat;

import io.staffos.app.web.ReportMarkdown.Source;
import io.staffos.app.web.ReportMarkdown.Step;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** What a downloaded report says, and what it leaves out. */
class ReportMarkdownTest {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    private static final String STEP =
            """
            {"nodeId":"n1","title":"整体变化","tool":"metric_change","sql":"SELECT '```' FROM fct",
             "lineage":{"datasets":["ds_trade"],"unverified":false,
               "resolvedTime":{"start":"2026-12-07","end":"2026-12-13",
                 "compare":{"wow":{"start":"2026-11-30","end":"2026-12-06"}}},
               "metrics":[{"name":"GMV","version":2,"source":"DEFAULT","dataset":"ds_trade",
                 "datasetName":"交易渠道日汇总","table":"fct_trade","formula":"SUM(pay_amount)",
                 "summary":"支付金额求和"}],
               "fields":[{"role":"QUERY_FILTER","fieldName":"大区","rule":"= 华东（本次提问过滤）","column":"area"},
                 {"role":"METRIC","fieldName":"支付金额","rule":"SUM(pay_amount)"}],
               "rowFilters":["大区 ∈ {华东}"],"maskedFields":["手机号"],"sqlParams":["华东"]},
             "freshness":[{"dataset":"ds_trade","name":"交易渠道日汇总","latest":"2026-12-13",
               "status":"LATE"}]}
            """;

    private static Source source(String steps, String conclusion) {
        JsonNode payload =
                JSON.readTree(
                        "{\"report\":{\"title\":\"GMV 归因\",\"conclusion\":"
                                + JSON.writeValueAsString(conclusion)
                                + ",\"claims\":[{\"text\":\"直播下滑\",\"kind\":\"FACT\"},"
                                + "{\"text\":\"可能与故障有关\",\"kind\":\"INFERENCE\"}]},\"stepLineages\":["
                                + steps
                                + "]}");
        JsonNode review =
                JSON.readTree(
                        "{\"verdict\":\"FAIL\",\"credibility\":\"MEDIUM\",\"checkedFigures\":3,"
                                + "\"issues\":[{\"claim\":1,\"problem\":\"缺少证据\"}]}");
        return new Source(
                "为什么下滑了",
                Instant.parse("2026-12-15T02:03:00Z"),
                "alice",
                Instant.parse("2026-12-15T03:05:00Z"),
                payload,
                review,
                List.of(new Step("整体变化", "下降 9.64%"), new Step("分渠道下钻", null)));
    }

    @Test
    void aReportNamesItsPeriodCaliberAndData() {
        assertThat(ReportMarkdown.write(source(STEP, "华东下滑"), ZONE, false))
                .isEqualTo(
                        """
                        # GMV 归因

                        - 提问：为什么下滑了
                        - 生成时间：2026-12-15 10:03
                        - 下载：alice，2026-12-15 11:05
                        - 审查：未通过，可信度中，核对数字 3 处
                          - 待复核：缺少证据

                        ## 结论

                        华东下滑

                        ## 证据

                        1. 直播下滑
                        2. （推断）可能与故障有关

                        ## 时间范围

                        - 2026-12-07 至 2026-12-13；周环比对比期 2026-11-30 至 2026-12-06

                        ## 筛选条件

                        - 大区 = 华东

                        ## 指标口径

                        - GMV（v2，默认口径）：支付金额求和

                        ## 数据来源

                        - 交易渠道日汇总，数据截至 2026-12-13（延迟）

                        ## 数据权限

                        以上数字只包含提问人有权查看的数据。

                        - 行级权限：大区 ∈ {华东}
                        - 脱敏字段：手机号

                        ## 分析步骤

                        1. 整体变化：下降 9.64%
                        2. 分渠道下钻（未完成）
                        """);
    }

    @Test
    void sqlIsWrittenOnlyWhenAskedForAndCannotCloseItsBlock() {
        assertThat(ReportMarkdown.write(source(STEP, "x"), ZONE, false))
                .doesNotContain("SELECT", "SUM(", "fct");
        assertThat(ReportMarkdown.write(source(STEP, "x"), ZONE, true))
                .contains("## 执行 SQL\n\n### 整体变化\n\n````sql\nSELECT '```' FROM fct\n````\n\n参数：华东");
    }

    @Test
    void textFromDataStaysPlain() {
        String text =
                ReportMarkdown.write(
                        source(STEP, "# 标题\n![x](http://a.test) <img src=x> *粗*"), ZONE, false);
        assertThat(text).contains("\n\\# 标题 !\\[x\\](http://a.test) \\<img src=x> \\*粗\\*\n");
    }

    @Test
    void differentPeriodsNameTheirStepsAndMissingOnesAreSaid() {
        String other =
                "{\"title\":\"历史走势\",\"lineage\":{\"datasets\":[\"ds_old\"],\"unverified\":true,"
                    + "\"resolvedTime\":{\"start\":\"2026-10-19\",\"end\":\"2026-12-13\",\"compare\":{}}}}";
        assertThat(ReportMarkdown.write(source(STEP + "," + other, "x"), ZONE, false))
                .contains("- 2026-10-19 至 2026-12-13（历史走势）", "（整体变化）")
                .contains("- 「历史走势」直接查询数据表，未经指标口径校验", "- ds_old");
        assertThat(ReportMarkdown.write(source("", "x"), ZONE, true))
                .contains("## 时间范围\n\n未记录。", "## 指标口径\n\n未记录。", "## 数据来源\n\n未记录。")
                .doesNotContain("执行 SQL");
    }
}
