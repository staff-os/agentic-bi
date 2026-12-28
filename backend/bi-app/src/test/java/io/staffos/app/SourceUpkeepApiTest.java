package io.staffos.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import com.zaxxer.hikari.HikariDataSource;
import io.staffos.app.store.ConnectionChecks;
import io.staffos.app.store.SourceAlerts;
import io.staffos.datasource.DataSourceRecord;
import io.staffos.datasource.DataSourceService;
import io.staffos.freshness.FreshnessNotifier;
import io.staffos.freshness.FreshnessStore;
import io.staffos.freshness.SyncService;
import io.staffos.monitor.InboxMessage;
import io.staffos.monitor.InboxStore;
import io.staffos.semantic.service.SemanticRepository;
import java.time.Clock;
import java.time.Duration;
import java.time.ZoneId;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;

/** 数据源的后台同步、同步周期、连接巡检和失败通知。 */
class SourceUpkeepApiTest extends ApiTestSupport {
    private static final String KEY = "upkeep";
    private static final String BASE = "/api/v1/datasources/" + KEY;

    @Autowired JdbcClient jdbc;
    @Autowired DataSourceService sources;
    @Autowired SourceAlerts alerts;
    @Autowired SemanticRepository semantics;
    @Autowired FreshnessStore freshness;
    @Autowired FreshnessNotifier notifier;
    @Autowired InboxStore inbox;
    @Autowired Clock clock;
    @Autowired ZoneId zone;
    private String sam;

    @BeforeEach
    void create() throws Exception {
        sam = token("sam");
        mvc.perform(
                        json(
                                post("/api/v1/datasources"),
                                sam,
                                q(
                                        "{'key':'upkeep','name':'巡检库','type':'H2','settings':{'database':'warehouse','username':'sa','maxPoolSize':2},'password':''}")))
                .andExpect(status().isCreated());
    }

    @AfterEach
    void clean() throws Exception {
        mvc.perform(as(delete(BASE), sam)).andExpect(status().isNoContent());
        jdbc.sql("DELETE FROM inbox_message").update();
    }

    /** 改写已保存的库名，模拟数据库下线或恢复。 */
    private void database(String from, String to) {
        int n =
                jdbc.sql("UPDATE data_source SET settings=REPLACE(settings,?,?) WHERE ds_key=?")
                        .params('"' + from + '"', '"' + to + '"', KEY)
                        .update();
        assertThat(n).isEqualTo(1);
    }

    private List<InboxMessage> messages(String user) {
        return inbox.list("t1", user, null, 50).stream()
                .filter(m -> m.title().contains("巡检库"))
                .toList();
    }

    private ConnectionChecks checks(int hours) {
        return new ConnectionChecks(
                jdbc,
                sources,
                alerts,
                Clock.offset(clock, Duration.ofHours(hours)),
                Duration.ofMinutes(15));
    }

    @Test
    void manualSyncRunsInTheBackground() throws Exception {
        assertThat(JsonPath.<String>read(body(as(get(BASE + "/sync"), sam)), "$.state"))
                .isEqualTo("IDLE");
        mvc.perform(as(post(BASE + "/sync"), token("alice"))).andExpect(status().isForbidden());
        mvc.perform(as(get(BASE + "/sync"), token("alice"))).andExpect(status().isForbidden());
        mvc.perform(as(post(BASE + "/sync"), sam)).andExpect(status().isAccepted());
        String done = finished();
        assertThat(JsonPath.<String>read(done, "$.state")).isEqualTo("OK");
        assertThat(JsonPath.<Boolean>read(done, "$.automatic")).isFalse();
        assertThat(JsonPath.<String>read(done, "$.startedBy")).isEqualTo("sam");
        assertThat(JsonPath.<String>read(done, "$.message")).startsWith("新增 0 张");
        assertThat(
                        JsonPath.<List<String>>read(
                                body(as(get(BASE + "/activity"), sam)), "$[*].action"))
                .contains("datasource.sync");
    }

    private String finished() throws Exception {
        long end = System.nanoTime() + Duration.ofSeconds(20).toNanos();
        while (true) {
            String run = body(as(get(BASE + "/sync"), sam));
            if (!"RUNNING".equals(JsonPath.<String>read(run, "$.state"))
                    || System.nanoTime() > end) {
                return run;
            }
            Thread.sleep(50);
        }
    }

    @Test
    void schedulesKeepTheirFrequency() throws Exception {
        String url = BASE + "/sync-schedule";
        String saved =
                body(
                        json(
                                put(url),
                                sam,
                                q(
                                        "{'enabled':true,'time':'01:20','frequency':'HOURLY','everyHours':4}")));
        assertThat(JsonPath.<String>read(saved, "$.frequency")).isEqualTo("HOURLY");
        String weekly =
                body(
                        json(
                                put(url),
                                sam,
                                q(
                                        "{'enabled':true,'time':'01:20','frequency':'WEEKLY','weekday':5}")));
        assertThat(weekly).isEqualTo(body(as(get(url), sam)));
        assertThat(JsonPath.<Integer>read(weekly, "$.weekday")).isEqualTo(5);
        // 旧客户端只传开关和时间，仍按每天执行
        String daily = body(json(put(url), sam, q("{'enabled':true,'time':'01:20'}")));
        assertThat(JsonPath.<String>read(daily, "$.frequency")).isEqualTo("DAILY");
        mvc.perform(
                        json(
                                put(url),
                                sam,
                                q(
                                        "{'enabled':true,'time':'01:20','frequency':'HOURLY','everyHours':5}")))
                .andExpect(status().isBadRequest());
    }

    @Test
    void aRecreatedSourceDoesNotInheritTheSchedule() throws Exception {
        String url = BASE + "/sync-schedule";
        body(json(put(url), sam, q("{'enabled':true,'time':'01:20'}")));
        mvc.perform(as(delete(BASE), sam)).andExpect(status().isNoContent());
        create();
        assertThat(JsonPath.<Boolean>read(body(as(get(url), sam)), "$.enabled")).isFalse();
    }

    @Test
    void unreachableSourcesAreReportedAfterTwoChecksAndOncePerOutage() {
        assertThat(checks(0).tick()).isZero();
        database("warehouse", "nosuchdb");
        checks(1).tick();
        assertThat(sources.get("t1", KEY).status()).isEqualTo(DataSourceRecord.Status.FAILED);
        assertThat(messages("sam")).isEmpty();
        // 首次失败后不等下一个周期，立即复查
        checks(0).tick();
        checks(2).tick();
        assertThat(messages("sam")).hasSize(1);
        assertThat(messages("alice")).isEmpty();
        assertThat(messages("sam").getFirst().title()).contains("无法连接");

        database("nosuchdb", "warehouse");
        checks(3).tick();
        assertThat(sources.get("t1", KEY).status()).isEqualTo(DataSourceRecord.Status.OK);
        database("warehouse", "nosuchdb");
        checks(4).tick();
        checks(4).tick();
        assertThat(messages("sam")).hasSize(2);
        database("nosuchdb", "warehouse");
    }

    @Test
    void failedScheduledSyncsAreReportedOncePerStreak() throws Exception {
        body(json(put(BASE + "/sync-schedule"), sam, q("{'enabled':true,'time':'03:00'}")));
        sources.pool(KEY).orElseThrow().unwrap(HikariDataSource.class).close();
        for (int day = 1; day <= 2; day++) {
            sync(day).tick();
        }
        String run = body(as(get(BASE + "/sync"), sam));
        assertThat(JsonPath.<String>read(run, "$.state")).isEqualTo("FAILED");
        assertThat(JsonPath.<Boolean>read(run, "$.automatic")).isTrue();
        String catalog = body(as(get("/api/v1/datasources?q=upkeep"), sam));
        assertThat(JsonPath.<String>read(catalog, "$[0].syncState")).isEqualTo("FAILED");
        assertThat(catalog).doesNotContain(JsonPath.<String>read(run, "$.message"));
        assertThat(freshness.syncProgress("t2", KEY)).isEmpty();
        assertThat(freshness.syncProgress("t2", null))
                .noneMatch(progress -> progress.key().equals(KEY));
        assertThat(body(as(get(BASE + "/sync"), sam))).isEqualTo(run);
        assertThat(messages("sam")).hasSize(1);
        assertThat(messages("sam").getFirst().title()).contains("定时同步失败");

        long version = sources.get("t1", KEY).version();
        mvc.perform(
                        json(
                                put(BASE + "?version=" + version),
                                sam,
                                q(
                                        "{'name':'巡检库','settings':{'database':'warehouse','username':'sa','maxPoolSize':3},'password':''}")))
                .andExpect(status().isOk());
        sync(3).tick();
        String schedule = body(as(get(BASE + "/sync-schedule"), sam));
        assertThat(JsonPath.<Boolean>read(schedule, "$.lastOk")).as(schedule).isTrue();
        assertThat(messages("sam")).hasSize(1);
    }

    private SyncService sync(int days) {
        return new SyncService(
                sources,
                semantics,
                freshness,
                notifier,
                Clock.offset(clock, Duration.ofDays(days)),
                zone,
                Runnable::run);
    }
}
