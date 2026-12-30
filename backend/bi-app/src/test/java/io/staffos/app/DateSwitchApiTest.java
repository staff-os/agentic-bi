package io.staffos.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import io.staffos.metrics.CaliberChange;
import io.staffos.metrics.MetricChangeStore;
import io.staffos.modeling.DatasetSpec;
import io.staffos.modeling.DatasetSpec.AggSpec;
import io.staffos.modeling.DatasetSpec.MetricSpec;
import io.staffos.semantic.model.Enums.Additivity;
import io.staffos.semantic.model.Enums.AggFunction;
import io.staffos.semantic.model.Enums.Polarity;
import io.staffos.semantic.model.TimePartitionBinding;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;
import tools.jackson.databind.json.JsonMapper;

/** 通过接口配置口径生效日期和分段底表，再取数核对。今天是 2026-12-15，流量归档表到 2026-08-16 为止。 */
@TestPropertySource(
        properties =
                "spring.datasource.url=jdbc:h2:mem:dateSwitch;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH")
class DateSwitchApiTest extends IsolatedApiTestSupport {
    private static final LocalDate CUT = LocalDate.of(2026, 8, 17);

    @Autowired JsonMapper mapper;
    @Autowired MetricChangeStore changes;

    private String query(String metric, LocalDate start, LocalDate end) {
        return q(
                "{'version':'semq/v1','metrics':[{'metric':'"
                        + metric
                        + "'}],'time':{'range':{'start':'"
                        + start
                        + "','end':'"
                        + end
                        + "'}}}");
    }

    private List<String> warnings(String user, String metric, LocalDate start, LocalDate end)
            throws Exception {
        String r = body(json(post("/api/v1/query"), token(user), query(metric, start, end)));
        return JsonPath.read(r, "$.warnings");
    }

    private long total(String metric, LocalDate start, LocalDate end) throws Exception {
        String r = body(json(post("/api/v1/query"), token("sam"), query(metric, start, end)));
        return JsonPath.<Number>read(r, "$.rows[0]." + metric).longValue();
    }

    private static String refund(String from) {
        return "{'definition':{'aggregation':{'fn':'SUM','field':'refund_amount'},"
                + "'filters':[{'field':'channel','op':'ne','values':['直播']}],'timeField':'dt',"
                + "'additivity':'ADDITIVE'"
                + (from == null ? "" : ",'effectiveFrom':'" + from + "'")
                + "},'reason':'直播退款另行核算'}";
    }

    @Test
    void theCaliberDateIsReviewedStoredAndShownInResults() throws Exception {
        String sam = token("sam");
        String ada = token("ada");
        String path = "/api/v1/metrics/refund_amount";
        mvc.perform(json(post(path + "/changes"), sam, q(refund("2026-12-20"))))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.definition.effectiveFrom").value("2026-12-20"))
                .andExpect(jsonPath("$.replaces").doesNotExist());
        // 口径生效日期还没有到：须设置计划生效时间，且计划时间不能更早。
        mvc.perform(as(post(path + "/changes/2/submit"), sam))
                .andExpect(status().isBadRequest())
                .andExpect(
                        jsonPath("$.message")
                                .value(org.hamcrest.Matchers.containsString("计划生效时间")));
        mvc.perform(
                        json(
                                post(path + "/changes/2/submit"),
                                sam,
                                q("{'policy':{'stages':[],'effectiveAt':'2026-12-18T00:00:00Z'}}")))
                .andExpect(status().isBadRequest())
                .andExpect(
                        jsonPath("$.message")
                                .value(org.hamcrest.Matchers.containsString("不能早于口径生效日期")));

        mvc.perform(json(put(path + "/changes/2"), sam, q(refund("2026-12-08"))))
                .andExpect(status().isOk());
        mvc.perform(as(post(path + "/changes/2/submit"), sam)).andExpect(status().isOk());
        LocalDate before = LocalDate.of(2026, 12, 1);
        LocalDate after = LocalDate.of(2026, 12, 14);
        assertThat(warnings("alice", "refund_amount", before, after))
                .noneMatch(w -> w.contains("口径"));

        mvc.perform(as(post(path + "/changes/2/approve"), ada)).andExpect(status().isOk());
        CaliberChange stored = changes.change("refund_amount@v2").orElseThrow();
        assertThat(stored.definition().effectiveFrom()).isEqualTo(LocalDate.of(2026, 12, 8));
        assertThat(stored.replaces()).isEqualTo("refund_amount@v1");
        assertThat(warnings("alice", "refund_amount", before, after))
                .singleElement()
                .asString()
                .contains("2026-12-08", "refund_amount@v1 → refund_amount@v2");
        assertThat(warnings("alice", "refund_amount", LocalDate.of(2026, 12, 8), after)).isEmpty();
        String detail = body(as(get(path), token("alice")));
        assertThat(JsonPath.<List<String>>read(detail, "$.versions[*].applies"))
                .containsExactly("至 2026-12-07", "2026-12-08 起");

        mvc.perform(json(post(path + "/rollback"), sam, q("{'reason':'测试完毕'}")))
                .andExpect(status().isOk());
        assertThat(warnings("alice", "refund_amount", before, after)).isEmpty();
    }

    @Test
    void segmentsAreSavedCheckedPublishedAndTraced() throws Exception {
        String sam = token("sam");
        String path = "/api/v1/datasets/split_traffic";
        String created =
                body(
                        json(
                                post("/api/v1/datasets"),
                                sam,
                                q(
                                        "{'key':'split_traffic','name':'分段流量','domain':'trade','dataSource':'warehouse','table':'fct_traffic_di'}")));
        assertThat(JsonPath.<List<Object>>read(created, "$.draft.segments")).isEmpty();
        DatasetSpec draft =
                mapper.readValue(
                        mapper.writeValueAsString(JsonPath.read(created, "$.draft")),
                        DatasetSpec.class);

        DatasetSpec overlapping = segmented(draft, CUT);
        mvc.perform(json(put(path + "?version=0"), sam, mapper.writeValueAsString(overlapping)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.draft.segments[0].targetTable").value("fct_traffic_his_di"))
                .andExpect(jsonPath("$.draft.segments[0].effectiveTo").value("2026-08-17"))
                .andExpect(jsonPath("$.draft.segments[1].label").value("新系统"));
        String checked = body(as(post(path + "/validate"), sam));
        assertThat(
                        JsonPath.<List<String>>read(
                                checked, "$.issues[?(@.target=='segments')].message"))
                .anyMatch(m -> m.contains("重叠"));
        mvc.perform(as(post(path + "/publish?version=1"), sam)).andExpect(status().isBadRequest());

        DatasetSpec split = segmented(draft, CUT.minusDays(1));
        mvc.perform(json(put(path + "?version=1"), sam, mapper.writeValueAsString(split)))
                .andExpect(status().isOk());
        mvc.perform(as(post(path + "/publish?version=2"), sam))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.dataset.draft.segments.length()").value(2));

        LocalDate a = CUT.minusDays(7);
        LocalDate b = CUT.plusDays(6);
        long old = total("split_pv", a, CUT.minusDays(1));
        long fresh = total("split_pv", CUT, b);
        assertThat(old).isPositive();
        assertThat(total("split_pv", a, b)).isEqualTo(old + fresh);
        assertThat(warnings("sam", "split_pv", a, b))
                .anyMatch(w -> w.contains("2026-08-17") && !w.contains("fct_traffic"));

        // 无 SQL 权限的用户看不到任何一张物理表名。
        String crossing = query("split_pv", a, b);
        String restricted = body(json(post("/api/v1/query"), token("alice"), crossing));
        assertThat(restricted).contains("split_pv").doesNotContain("fct_traffic");

        String source =
                body(
                        json(
                                post("/api/v1/semantic/lineage"),
                                sam,
                                q(
                                        "{'kind':'source','key':'warehouse','table':'fct_traffic_his_di'}")));
        assertThat(source).contains("fct_traffic_his_di", "分段浏览量");
    }

    private static DatasetSpec segmented(DatasetSpec d, LocalDate oldUntil) {
        return new DatasetSpec(
                d.key(),
                d.name(),
                d.description(),
                d.domain(),
                d.dataSource(),
                "省份、渠道和日",
                d.freshnessSla(),
                d.base(),
                d.joins(),
                d.timeField(),
                d.fields(),
                d.dimensions(),
                List.of(
                        new MetricSpec(
                                "split_pv",
                                "分段浏览量",
                                List.of(),
                                "",
                                new AggSpec(AggFunction.SUM, "page_view"),
                                null,
                                null,
                                List.of(),
                                Additivity.ADDITIVE,
                                "次",
                                "number",
                                Polarity.HIGHER_BETTER,
                                null)),
                List.of(
                        new TimePartitionBinding("fct_traffic_his_di", null, oldUntil, "旧系统"),
                        new TimePartitionBinding("fct_traffic_di", CUT, null, "新系统")),
                List.of());
    }
}
