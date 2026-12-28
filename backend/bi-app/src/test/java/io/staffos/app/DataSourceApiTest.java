package io.staffos.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import io.staffos.datasource.DataSourceService;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

class DataSourceApiTest extends ApiTestSupport {
    @Autowired DataSourceService sources;

    private static String h2(String key, String database, String password) {
        return q(
                "{'key':'"
                        + key
                        + "','name':'演示库副本','description':'e2e','type':'H2',"
                        + "'settings':{'database':'"
                        + database
                        + "','username':'sa','maxPoolSize':2},'password':'"
                        + password
                        + "'}");
    }

    @Test
    void builtInWarehouseIsListedSyncedAndProtected() throws Exception {
        String sam = token("sam");
        String list = body(as(get("/api/v1/datasources"), sam));
        List<Map<String, Object>> sources = list(list, "$[?(@.key=='warehouse')]");
        assertThat(sources).hasSize(1);
        Map<String, Object> w = sources.get(0);
        assertThat(w.get("builtIn")).isEqualTo(true);
        assertThat(w.get("status")).isEqualTo("OK");
        assertThat(w.get("hasPassword")).isEqualTo(false);
        assertThat((Integer) w.get("usageCount")).isPositive();
        assertThat(JsonPath.<Integer>read(w, "$.lastSync.tables")).isPositive();

        mvc.perform(as(delete("/api/v1/datasources/warehouse"), sam))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("CONFLICT"));
        String preview =
                body(
                        as(
                                get(
                                        "/api/v1/datasources/warehouse/preview?schema=public&name=fct_trade_di"),
                                sam));
        assertThat(JsonPath.<List<String>>read(preview, "$.masked"))
                .containsExactly("top_buyer_phone");
        List<String> phones = JsonPath.read(preview, "$.rows[*][9]");
        assertThat(phones).isNotEmpty().allMatch(v -> v == null || v.equals("******"));
        String usage = body(as(get("/api/v1/datasources/warehouse/usage"), sam));
        assertThat(list(usage, "$[*]")).isNotEmpty();
    }

    @Test
    void searchesSyncedColumnsWithoutPreviewingRows() throws Exception {
        String sam = token("sam");
        String path = "/api/v1/datasources/warehouse/columns";
        mvc.perform(as(get(path).param("q", " PAY_AMOUNT "), sam))
                .andExpect(status().isOk())
                .andExpect(
                        jsonPath("$.hits[*].table")
                                .value(org.hamcrest.Matchers.hasItem("fct_trade_di")))
                .andExpect(
                        jsonPath("$.hits[*].column.name")
                                .value(org.hamcrest.Matchers.hasItem("pay_amount")))
                .andExpect(jsonPath("$.rows").doesNotExist());
        mvc.perform(as(get(path).param("offset", "-1"), sam)).andExpect(status().isBadRequest());
        mvc.perform(as(get(path).param("dataType", "missing_type"), sam))
                .andExpect(jsonPath("$.total").value(0))
                .andExpect(jsonPath("$.dataTypes").isNotEmpty());
    }

    @Test
    void columnsNobodyModeledAreMaskedByName() throws Exception {
        String sam = token("sam");
        mvc.perform(json(post("/api/v1/datasources"), sam, h2("unmodeled", "warehouse", "")))
                .andExpect(status().isCreated());
        try {
            String preview =
                    body(
                            as(
                                    get(
                                            "/api/v1/datasources/unmodeled/preview?schema=public&name=fct_trade_di"),
                                    sam));
            assertThat(JsonPath.<List<String>>read(preview, "$.masked"))
                    .containsExactly("top_buyer_phone");
            // The saved settings read back equal, so requests share one pool.
            assertThat(sources.pool("unmodeled").orElseThrow())
                    .isSameAs(sources.pool("unmodeled").orElseThrow());
        } finally {
            mvc.perform(as(delete("/api/v1/datasources/unmodeled"), sam))
                    .andExpect(status().isNoContent());
        }
    }

    @Test
    void stewardsCreateTestBrowseEditAndDeleteASource() throws Exception {
        String sam = token("sam");
        String types = body(as(get("/api/v1/datasources/types"), sam));
        assertThat(list(types, "$[?(@.type=='MYSQL' && @.available==true)]")).hasSize(1);
        // Oracle needs a driver the deployment provides, and the tests have none.
        assertThat(list(types, "$[?(@.type=='ORACLE' && @.direct==false && @.available==false)]"))
                .hasSize(1);
        assertThat(list(types, "$[?(@.type=='ORACLE' && @.supportsSchema==true)]")).hasSize(1);
        assertThat(list(types, "$[?(@.type=='CLICKHOUSE' && @.direct==true)]")).hasSize(1);
        assertThat(list(types, "$[?(@.type=='SQLSERVER' && @.direct==true)].defaultSchema"))
                .isEqualTo(List.of("dbo"));
        assertThat(list(types, "$[?(@.type=='SQLSERVER')].sslModes[0]"))
                .isEqualTo(List.of("REQUIRED"));

        String failed =
                body(json(post("/api/v1/datasources/test"), sam, h2("copy", "nosuchdb", "")));
        assertThat(JsonPath.<Boolean>read(failed, "$.ok")).isFalse();
        assertThat(JsonPath.<String>read(failed, "$.kind")).isEqualTo("DATABASE_NOT_FOUND");

        mvc.perform(json(post("/api/v1/datasources"), sam, h2("copy", "nosuchdb", "")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.details.kind").value("DATABASE_NOT_FOUND"));

        mvc.perform(json(post("/api/v1/datasources"), sam, h2("copy", "warehouse", "")))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("OK"))
                .andExpect(jsonPath("$.hasPassword").value(true))
                .andExpect(jsonPath("$.settings.password").doesNotExist())
                .andExpect(jsonPath("$.syncState").value("IDLE"))
                .andExpect(jsonPath("$.lastSync.tables").isNumber());
        mvc.perform(json(post("/api/v1/datasources"), sam, h2("copy", "warehouse", "")))
                .andExpect(status().isConflict());

        String tables = body(as(get("/api/v1/datasources/copy/tables?q=trade"), sam));
        List<Map<String, Object>> found = list(tables, "$[*]");
        assertThat(found).isNotEmpty();
        String schema = (String) found.get(0).get("schema");
        String name = (String) found.get(0).get("name");
        mvc.perform(
                        as(
                                get(
                                        "/api/v1/datasources/copy/table?schema="
                                                + schema
                                                + "&name="
                                                + name),
                                sam))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.columns").isArray());
        mvc.perform(
                        as(
                                get(
                                        "/api/v1/datasources/copy/preview?schema="
                                                + schema
                                                + "&name="
                                                + name),
                                sam))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.rows.length()").value(50));
        mvc.perform(
                        as(
                                get(
                                        "/api/v1/datasources/copy/preview?schema="
                                                + schema
                                                + "&name=nope"),
                                sam))
                .andExpect(status().isNotFound());

        String edit =
                q(
                        "{'name':'副本（改名）','settings':{'database':'warehouse','username':'sa','maxPoolSize':2},'password':''}");
        mvc.perform(json(put("/api/v1/datasources/copy?version=1"), sam, edit))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.name").value("副本（改名）"))
                .andExpect(jsonPath("$.version").value(2));
        mvc.perform(json(put("/api/v1/datasources/copy?version=1"), sam, edit))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.details.currentVersion").value(2));
        String draftWithStoredPassword =
                body(
                        json(
                                post("/api/v1/datasources/test?key=copy"),
                                sam,
                                h2("copy", "warehouse", "")));
        assertThat(JsonPath.<Boolean>read(draftWithStoredPassword, "$.ok")).isTrue();
        mvc.perform(as(post("/api/v1/datasources/copy/test"), sam))
                .andExpect(jsonPath("$.ok").value(true));
        mvc.perform(as(post("/api/v1/datasources/copy/sync"), sam))
                .andExpect(status().isAccepted());
        for (int i = 0; i < 200 && syncing(sam); i++) {
            Thread.sleep(50);
        }
        assertThat(syncing(sam)).isFalse();
        mvc.perform(as(get("/api/v1/datasources/copy"), sam))
                .andExpect(jsonPath("$.syncState").value("OK"));
        mvc.perform(as(get("/api/v1/datasources?q=copy&type=H2&status=OK"), sam))
                .andExpect(jsonPath("$[0].syncState").value("OK"))
                .andExpect(jsonPath("$[0].affected").doesNotExist());

        String activity = body(as(get("/api/v1/datasources/copy/activity"), sam));
        List<String> actions = JsonPath.read(activity, "$[*].action");
        assertThat(actions)
                .contains(
                        "datasource.create",
                        "datasource.update",
                        "datasource.test",
                        "datasource.sync",
                        "datasource.preview");

        mvc.perform(as(delete("/api/v1/datasources/copy"), sam)).andExpect(status().isNoContent());
        mvc.perform(as(get("/api/v1/datasources/copy"), sam)).andExpect(status().isNotFound());
    }

    private boolean syncing(String token) throws Exception {
        String run = body(as(get("/api/v1/datasources/copy/sync"), token));
        return "RUNNING".equals(JsonPath.<String>read(run, "$.state"));
    }

    @Test
    void validationNamesTheField() throws Exception {
        String sam = token("sam");
        mvc.perform(json(post("/api/v1/datasources"), sam, h2("Bad Key", "warehouse", "")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"))
                .andExpect(jsonPath("$.details.field").value("key"));
        String mysqlInjection =
                q(
                        "{'key':'mysql1','name':'m','type':'MYSQL','settings':{'host':'db.example.com',"
                            + "'database':'sales','username':'u','params':{'allowLoadLocalInfile':'true'}},'password':'p'}");
        mvc.perform(json(post("/api/v1/datasources"), sam, mysqlInjection))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.details.field").value("params"));
    }

    @Test
    void analystsAndViewersAreRefused() throws Exception {
        for (String user : List.of("alice", "guest")) {
            String t = token(user);
            mvc.perform(as(get("/api/v1/datasources"), t)).andExpect(status().isForbidden());
            mvc.perform(as(get("/api/v1/datasources/warehouse/columns"), t))
                    .andExpect(status().isForbidden());
            mvc.perform(json(post("/api/v1/datasources/test"), t, h2("x", "warehouse", "")))
                    .andExpect(status().isForbidden());
        }
    }
}
