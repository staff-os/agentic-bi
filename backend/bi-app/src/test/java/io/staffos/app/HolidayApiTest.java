package io.staffos.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import io.staffos.app.store.HolidayCalendars;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import org.hamcrest.Matchers;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.TestPropertySource;
import tools.jackson.databind.json.JsonMapper;

/** 节假日安排只由本租户管理员维护，保存后马上用于取数。 */
@TestPropertySource(
        properties =
                "spring.datasource.url=jdbc:h2:mem:holidays;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH;DB_CLOSE_DELAY=-1")
class HolidayApiTest extends ApiTestSupport {
    private static final String BASE = "/api/v1/holidays";
    private static final String QUERY =
            "{'version':'semq/v1','metrics':['gmv'],'time':{'range':{'start':'2026-10-01',"
                    + "'end':'2026-10-10'},'days':'workday'}}";

    @Autowired JsonMapper json;
    @Autowired JdbcClient jdbc;
    @Autowired HolidayCalendars calendars;

    @BeforeEach
    void clear() throws Exception {
        for (int year : new int[] {2025, 2026}) {
            mvc.perform(as(delete(BASE + "/" + year), token("ada")));
        }
    }

    private String draft(String days) {
        return json.writeValueAsString(Map.of("days", days));
    }

    @Test
    void anAdministratorImportsAYearAndQueriesUseIt() throws Exception {
        String ada = token("ada");
        mvc.perform(json(post("/api/v1/query"), ada, q(QUERY)))
                .andExpect(status().is4xxClientError())
                .andExpect(content().string(Matchers.containsString("2026 年的节假日安排")));
        mvc.perform(
                        json(
                                put(BASE + "/2026"),
                                ada,
                                draft("# 国庆\n2026-10-10，补班，国庆\n2026-10-01至2026-10-07,休,十一\n")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.canManage").value(true))
                .andExpect(jsonPath("$.years[0].year").value(2026))
                .andExpect(
                        jsonPath("$.years[0].days")
                                .value("2026-10-01~2026-10-07,放假,国庆节\n2026-10-10,上班,国庆节"))
                .andExpect(jsonPath("$.years[0].updatedBy").value("ada"));
        String done =
                mvc.perform(json(post("/api/v1/query"), ada, q(QUERY)))
                        .andExpect(status().isOk())
                        .andReturn()
                        .getResponse()
                        .getContentAsString(StandardCharsets.UTF_8);
        // 10 月 8 日、9 日是平日，10 日（周六）调休上班。
        assertThat(JsonPath.<Integer>read(done, "$.lineage.resolvedTime.only.dates.length()"))
                .isEqualTo(3);

        mvc.perform(as(delete(BASE + "/2026"), ada))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.years").isEmpty());
        mvc.perform(json(post("/api/v1/query"), ada, q(QUERY)))
                .andExpect(status().is4xxClientError());
        mvc.perform(as(delete(BASE + "/2026"), ada)).andExpect(status().isNotFound());
    }

    @Test
    void othersMayOnlyLook() throws Exception {
        mvc.perform(json(put(BASE + "/2026"), token("ada"), draft("2026-01-01,放假,元旦")))
                .andExpect(status().isOk());
        for (String user : new String[] {"sam", "alice"}) {
            mvc.perform(as(get(BASE), token(user)))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.canManage").value(false))
                    .andExpect(jsonPath("$.years.length()").value(1));
            mvc.perform(json(put(BASE + "/2026"), token(user), draft("2026-01-02,放假,元旦")))
                    .andExpect(status().isForbidden());
            mvc.perform(as(delete(BASE + "/2026"), token(user))).andExpect(status().isForbidden());
        }
    }

    @Test
    void mistakesAreReportedByLineAndChangeNothing() throws Exception {
        String ada = token("ada");
        mvc.perform(json(put(BASE + "/2026"), ada, draft("2026-01-01,放假,元旦")))
                .andExpect(status().isOk());
        for (var wrong :
                Map.of(
                                "", "没有内容",
                                "2026-01-01,放假,元旦\n2026-01-01,放假,元旦", "第 2 行",
                                "2025-05-01,放假,劳动节", "日期不在 2026 年",
                                "2026-10-08,上班,国庆节", "不是周末",
                                "2026-07-01,放假,暑假", "不认识节日")
                        .entrySet()) {
            mvc.perform(json(put(BASE + "/2026"), ada, draft(wrong.getKey())))
                    .andExpect(status().isBadRequest())
                    .andExpect(content().string(Matchers.containsString(wrong.getValue())));
        }
        mvc.perform(json(put(BASE + "/1900"), ada, draft("1900-01-01,放假,元旦")))
                .andExpect(status().isBadRequest());
        mvc.perform(as(get(BASE), ada))
                .andExpect(jsonPath("$.years[0].days").value("2026-01-01,放假,元旦"));
    }

    @Test
    void anotherTenantsCalendarIsNeverUsed() throws Exception {
        jdbc.sql(
                        "INSERT INTO holiday_calendar (tenant_id, calendar_year, days, updated_by,"
                                + " updated_at) VALUES ('t9', 2026, '2026-01-01,放假,元旦', 'root',"
                                + " CURRENT_TIMESTAMP)")
                .update();
        assertThat(calendars.of("t9").has(2026)).isTrue();
        assertThat(calendars.of("t1").has(2026)).isFalse();
        mvc.perform(as(get(BASE), token("ada"))).andExpect(jsonPath("$.years").isEmpty());
    }
}
